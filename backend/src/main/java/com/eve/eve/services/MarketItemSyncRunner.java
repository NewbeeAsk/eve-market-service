package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * eve-034 sync speedup (plans/designs/2026-12-14-eve-034-sync-speedup.md) - run() is now two
 * phases:
 * <ol>
 *   <li><b>Order book</b>: the hub region's WHOLE order book via EsiMarketClient.getRegionOrders
 *   (page 1, then pages 2..X-Pages in parallel), each page folded straight into the best hub-
 *   station buy/sell price per type_id - ~427 calls for The Forge instead of ~39,400 per-type_id
 *   buy/sell calls, so the market-order token budget (2 tokens/call, 12000/15m) never blocks.
 *   Any page failing (after retries) fails the whole hub run: a partial order book would save
 *   wrong best prices.</li>
 *   <li><b>History + save</b>: only the type_ids with BOTH a buy and a sell order at the hub
 *   station (eve-032/033 skip semantics, applied before any per-type_id call) get one history
 *   call each, no longer queued behind the order-route limiter.</li>
 * </ol>
 * The old per-region market-types list (and its hardcoded esi.page-start/page-end, which had
 * already fallen one page short of ESI's real count) is gone: type_ids come from the orders.
 *
 * Pre-eve-034-speedup description, still accurate for phase 2: persists one ItemSnapshot per
 * type_id against its seeded Item master (eve-031: Item is now a static master row, looked up by
 * type_id rather than re-fetched from ESI's item-detail call), extracted out of
 * ManageMarketInformationService (single responsibility + the 300-line class size limit). Each
 * type_id's 3 ESI calls (buy orders, sell orders, history) run on a bounded thread pool (cap from
 * esiProperties.concurrency), gated by an EsiRateLimiter that also backs off new work when ESI's
 * X-Esi-Error-Limit-Remain feedback runs low, AND by a wholly separate EsiOrderRateLimiter pacing
 * the market-order-group calls (buy/sell orders) against ESI's independent X-Ratelimit-* budget
 * on that route (Critical-2 fix). A type_id with no seeded Item master is fetched from ESI and
 * saved on the spot (eve-038). A failing type_id is logged and counted, not allowed to silently
 * abort the whole sync or the rest of the batch; if any type_id failed, run() throws after all
 * work completes so the caller's single-flight guard can record the sync as failed instead of a
 * false "succeeded".
 *
 * Critical-1 fix: every ESI call site routes its response (success OR failure) through a
 * record-headers helper, since a non-2xx response is exactly when ESI's error-limit budget
 * actually decrements - EsiClientException now carries the parsed headers specifically so this
 * is possible. A 420 status is treated as an authoritative "exhausted now" signal (forcing the
 * tracked remain to 0, using the response's own reset window or EsiProperties' configured
 * default), not an ordinary per-type_id failure to log-and-move past.
 */
@Component
public class MarketItemSyncRunner {

    private static final Logger log = LoggerFactory.getLogger(MarketItemSyncRunner.class);
    private static final int ESI_ERROR_LIMITED_STATUS = 420;
    // Bounded grace period (Anti-Unbounded-Loop rule) for interrupted workers to actually stop
    // after shutdownNow(), closing the MEDIUM-5 gap where the single-flight guard could flip
    // syncRunning=false while old workers were still mid-request/mid-save.
    private static final long SHUTDOWN_GRACE_PERIOD_MILLIS = 5000;

    private final EsiMarketClient esiMarketClient;
    private final ItemProfitCalculator itemProfitCalculator;
    private final ItemRepository itemRepository;
    private final ItemSnapshotRepository itemSnapshotRepository;
    private final EsiProperties esiProperties;
    // eve-039: lives as long as this singleton runner, so it carries over between sync runs.
    private final MarketHistoryCache historyCache;

    @Autowired
    public MarketItemSyncRunner(EsiMarketClient esiMarketClient, ItemProfitCalculator itemProfitCalculator,
                                 ItemRepository itemRepository, ItemSnapshotRepository itemSnapshotRepository,
                                 EsiProperties esiProperties) {
        this(esiMarketClient, itemProfitCalculator, itemRepository, itemSnapshotRepository, esiProperties,
                new MarketHistoryCache(Clock.systemUTC()));
    }

    // Test seam: lets a test share one cache (with a controlled clock) across runs.
    MarketItemSyncRunner(EsiMarketClient esiMarketClient, ItemProfitCalculator itemProfitCalculator,
                          ItemRepository itemRepository, ItemSnapshotRepository itemSnapshotRepository,
                          EsiProperties esiProperties, MarketHistoryCache historyCache) {
        this.esiMarketClient = esiMarketClient;
        this.itemProfitCalculator = itemProfitCalculator;
        this.itemRepository = itemRepository;
        this.itemSnapshotRepository = itemSnapshotRepository;
        this.esiProperties = esiProperties;
        this.historyCache = historyCache;
    }

    public List<OrderDetail> run(EsiProperties.Hub hub) {
        // One deadline bounds BOTH phases together (Anti-Unbounded-Loop rule), so the order-book
        // phase can't silently double the configured max sync duration.
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(esiProperties.getConcurrency().getMaxSyncDurationMillis());
        // Captured ONCE, here, rather than per-item-call on scattered worker threads: the whole
        // run represents one "snapshot moment", so every Item saved by this run must carry this
        // exact same date (see pullAndSaveTypeId below) - not the last-ESI-history-trade-date
        // (which can be weeks/months stale for rarely-traded items; the root-cause bug this
        // fixes) and not truncated to calendar-day (multiple real snapshots per day, from
        // running the sync several times daily, are legitimate and must not collapse together).
        Date syncDate = Date.from(Instant.now());
        EsiRateLimiter rateLimiter = new EsiRateLimiter(esiProperties.getConcurrency());
        EsiOrderRateLimiter orderRateLimiter = new EsiOrderRateLimiter(
                esiProperties.getOrderRateLimit().getLimit(), esiProperties.getOrderRateLimit().getWindowMillis());
        // Stateless (reads config, sleeps) - rebuilt fresh per run() purely to match the
        // lifecycle of rateLimiter/orderRateLimiter above, keeping the constructor exactly as
        // null-safe as before this eve-020 change (a hand-written MarketItemSyncRunner subclass
        // in MarketControllerSyncHistoryIntegrationTest overrides run(Hub) and constructs with
        // all null args, including esiProperties, specifically because it never touches this
        // logic).
        EsiCallRetrier callRetrier = new EsiCallRetrier(esiProperties.getConcurrency());
        ExecutorService pullExecutor = Executors.newFixedThreadPool(esiProperties.getConcurrency().getMaxConcurrentTypeIdPulls());

        Map<Integer, HubBestPrices> orderBook = fetchHubOrderBook(
                hub, pullExecutor, rateLimiter, orderRateLimiter, callRetrier, deadlineNanos);
        List<Integer> typeIds = orderBook.entrySet().stream()
                .filter(entry -> entry.getValue().hasBothSides())
                .map(Map.Entry::getKey)
                .toList();
        // eve-044: a type_id with buy orders but no sell order at the hub station still gets a
        // snapshot - its best buy is what the Appraisal page sells it for - but without sell,
        // profit or history (no ESI call). A type_id with only sell orders is skipped (no
        // snapshot, NOT a failure), as before (eve-032/033).
        List<Integer> buyOnlyTypeIds = orderBook.entrySet().stream()
                .filter(entry -> entry.getValue().hasBuyOnly())
                .map(Map.Entry::getKey)
                .toList();
        log.info("Hub {}: order book has {} type_id(s) at station {}, {} with both buy and sell orders, {} with buy orders only",
                hub.getSlug(), orderBook.size(), hub.getStationId(), typeIds.size(), buyOnlyTypeIds.size());

        AtomicInteger failureCount = new AtomicInteger(0);
        AtomicInteger historyReused = new AtomicInteger(0);
        for (Integer typeId : typeIds) {
            HubBestPrices prices = orderBook.get(typeId);
            pullExecutor.execute(() -> pullAndSaveTypeId(typeId, prices, hub, rateLimiter, callRetrier, failureCount,
                    historyReused, syncDate));
        }
        for (Integer typeId : buyOnlyTypeIds) {
            OrderDetail bestBuy = orderBook.get(typeId).bestBuy();
            pullExecutor.execute(() -> saveBuyOnlyTypeId(typeId, bestBuy, hub, rateLimiter, callRetrier, failureCount, syncDate));
        }
        pullExecutor.shutdown();
        awaitPullsFinished(pullExecutor, deadlineNanos);
        log.info("Hub {}: history reused from cache for {} of {} type_id(s), fetched from ESI for the rest",
                hub.getSlug(), historyReused.get(), typeIds.size());

        if (failureCount.get() > 0) {
            throw new RuntimeException("Market sync completed with " + failureCount.get()
                    + " failed type_id pull(s) out of " + (typeIds.size() + buyOnlyTypeIds.size()));
        }
        return new ArrayList<>();
    }

    /**
     * Waits for the pull executor to finish, bounded by esiProperties.concurrency.maxSyncDurationMillis
     * (Anti-Unbounded-Loop rule: a single stuck type_id pull must not be able to hang a sync
     * forever even with per-request HTTP timeouts in place). On timeout or interruption, stops
     * the remaining workers via shutdownNow() and then waits (bounded) for them to actually
     * notice the interrupt and stop (MEDIUM-5 fix) before returning/throwing, instead of racing
     * ahead while they are still mid-request/mid-save.
     */
    private void awaitPullsFinished(ExecutorService pullExecutor, long deadlineNanos) {
        boolean finishedInTime;
        try {
            finishedInTime = pullExecutor.awaitTermination(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            pullExecutor.shutdownNow();
            awaitShutdownNowTermination(pullExecutor);
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for market sync type_id pulls to finish", e);
        }
        if (!finishedInTime) {
            pullExecutor.shutdownNow();
            awaitShutdownNowTermination(pullExecutor);
            throw new RuntimeException("Market sync timed out after "
                    + esiProperties.getConcurrency().getMaxSyncDurationMillis()
                    + "ms waiting for type_id pulls to finish");
        }
    }

    private void awaitShutdownNowTermination(ExecutorService pullExecutor) {
        try {
            pullExecutor.awaitTermination(SHUTDOWN_GRACE_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Phase 1 (eve-034 sync speedup): walks the hub region's whole order book - page 1 on the
     * calling thread to learn X-Pages, then pages 2..N in parallel on {@code executor} - folding
     * every page straight into the best hub-station buy (max) / sell (min) per type_id, so the
     * raw ~426k orders (~97 MB of JSON for The Forge) are never held in memory at once.
     *
     * Any page that still fails after EsiCallRetrier's retries fails the WHOLE run (its exception
     * is rethrown as-is): a partial order book would quietly save wrong best prices for every
     * type_id on the missing page (Anti-Fallback rule). Remaining page fetches are stopped first.
     */
    private Map<Integer, HubBestPrices> fetchHubOrderBook(EsiProperties.Hub hub, ExecutorService executor,
                                                           EsiRateLimiter rateLimiter, EsiOrderRateLimiter orderRateLimiter,
                                                           EsiCallRetrier callRetrier, long deadlineNanos) {
        Map<Integer, HubBestPrices> orderBook = new ConcurrentHashMap<>();
        EsiResponse<List<OrderDetail>> firstPage;
        try {
            firstPage = fetchOrderPage(hub, 1, rateLimiter, orderRateLimiter, callRetrier);
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while fetching the order book for hub " + hub.getSlug(), e);
        } catch (RuntimeException e) {
            executor.shutdownNow();
            throw e;
        }
        Integer pageCount = firstPage.pages();
        if (pageCount == null) {
            executor.shutdownNow();
            // Anti-Fallback: ESI always sends X-Pages on this route - assuming "1 page" would
            // silently sync a fraction of the region and report success.
            throw new IllegalStateException("ESI region order book for hub " + hub.getSlug()
                    + " returned no X-Pages header - cannot know how many pages to fetch");
        }
        foldIntoOrderBook(firstPage.body(), hub, orderBook);

        List<Future<?>> pageFetches = new ArrayList<>();
        for (int page = 2; page <= pageCount; page++) {
            int pageNumber = page;
            pageFetches.add(executor.submit(() -> {
                foldIntoOrderBook(fetchOrderPage(hub, pageNumber, rateLimiter, orderRateLimiter, callRetrier).body(),
                        hub, orderBook);
                return null;
            }));
        }
        for (Future<?> pageFetch : pageFetches) {
            awaitPageFetch(pageFetch, executor, hub, deadlineNanos);
        }
        log.info("Hub {}: fetched {} order book page(s)", hub.getSlug(), pageCount);
        return orderBook;
    }

    private void awaitPageFetch(Future<?> pageFetch, ExecutorService executor, EsiProperties.Hub hub, long deadlineNanos) {
        try {
            pageFetch.get(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            executor.shutdownNow();
            awaitShutdownNowTermination(executor);
            if (e.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException("Order book page fetch failed for hub " + hub.getSlug(), e.getCause());
        } catch (TimeoutException e) {
            executor.shutdownNow();
            awaitShutdownNowTermination(executor);
            throw new RuntimeException("Market sync timed out after "
                    + esiProperties.getConcurrency().getMaxSyncDurationMillis()
                    + "ms fetching the order book for hub " + hub.getSlug(), e);
        } catch (InterruptedException e) {
            executor.shutdownNow();
            awaitShutdownNowTermination(executor);
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while fetching the order book for hub " + hub.getSlug(), e);
        }
    }

    /**
     * One order-book page through the same market-order gating every order call has always had:
     * error budget + order-route token limiter INSIDE the retried lambda (HIGH-1), headers of
     * every attempt recorded into both limiters (Critical-1/2).
     */
    private EsiResponse<List<OrderDetail>> fetchOrderPage(EsiProperties.Hub hub, int page, EsiRateLimiter rateLimiter,
                                                           EsiOrderRateLimiter orderRateLimiter, EsiCallRetrier callRetrier)
            throws InterruptedException {
        return callAndRecordOrderLimit(orderRateLimiter, rateLimiter, callRetrier, () -> {
            rateLimiter.awaitErrorBudget();
            orderRateLimiter.acquire();
            return esiMarketClient.getRegionOrders(hub.getRegionId(), page);
        });
    }

    /**
     * eve-033/eve-034: only orders physically at the hub's station count, so max(buy) and
     * min(sell) are always mutually matchable at one location. location_id is a String (Jackson
     * coerces ESI's numeric JSON into it) - compared via String.valueOf(), not parsed. `range`
     * is deliberately NOT considered: station-only filtering can never produce a crossed-market
     * false match, only miss an order whose wider range could also reach the hub (accepted KISS
     * tradeoff).
     */
    private void foldIntoOrderBook(List<OrderDetail> orders, EsiProperties.Hub hub, Map<Integer, HubBestPrices> orderBook) {
        String hubStationId = String.valueOf(hub.getStationId());
        for (OrderDetail order : orders) {
            if (order.getType_id() == null || order.getPrice() == null || !hubStationId.equals(order.getLocation_id())) {
                continue;
            }
            orderBook.merge(order.getType_id(), HubBestPrices.of(order), HubBestPrices::merge);
        }
    }

    private static long remainingNanos(long deadlineNanos) {
        return Math.max(0, deadlineNanos - System.nanoTime());
    }

    /** Best hub-station buy (highest price) and sell (lowest price) for one type_id; either may be null. */
    private record HubBestPrices(OrderDetail bestBuy, OrderDetail bestSell) {
        static HubBestPrices of(OrderDetail order) {
            return order.isBuyOrder() ? new HubBestPrices(order, null) : new HubBestPrices(null, order);
        }

        HubBestPrices merge(HubBestPrices other) {
            return new HubBestPrices(higher(bestBuy, other.bestBuy), lower(bestSell, other.bestSell));
        }

        boolean hasBothSides() {
            return bestBuy != null && bestSell != null;
        }

        boolean hasBuyOnly() {
            return bestBuy != null && bestSell == null;
        }

        private static OrderDetail higher(OrderDetail a, OrderDetail b) {
            if (a == null) return b;
            if (b == null) return a;
            return b.getPrice() > a.getPrice() ? b : a;
        }

        private static OrderDetail lower(OrderDetail a, OrderDetail b) {
            if (a == null) return b;
            if (b == null) return a;
            return b.getPrice() < a.getPrice() ? b : a;
        }
    }

    private void pullAndSaveTypeId(int typeId, HubBestPrices prices, EsiProperties.Hub hub, EsiRateLimiter rateLimiter,
                                    EsiCallRetrier callRetrier, AtomicInteger failureCount, AtomicInteger historyReused,
                                    Date syncDate) {
        // acquired tracks whether rateLimiter actually took a permit: acquire() can throw
        // (InterruptedException, or EsiRateLimitExhaustedException when the ESI error budget
        // never recovered) WITHOUT taking one, so release() must only run when it succeeded -
        // calling it unconditionally would hand back a permit nothing took, corrupting the cap.
        boolean acquired = false;
        try {
            rateLimiter.acquire();
            acquired = true;
            int regionId = hub.getRegionId();

            // eve-034 sync speedup: the buy/sell side already came from the bulk order book
            // (phase 1) - only this type_id's history call remains. HIGH-1: awaitErrorBudget()
            // runs INSIDE the retried lambda, so every attempt (including retries) is gated.
            // eve-039: ESI publishes history once a day; reuse the entry fetched earlier until its
            // Expires (next downtime) instead of downloading the same data again.
            Optional<HistoryDetail> cachedHistory = historyCache.lookup(regionId, typeId);
            HistoryDetail historyDataToday;
            if (cachedHistory.isPresent()) {
                historyDataToday = cachedHistory.get();
                historyReused.incrementAndGet();
            } else {
                EsiResponse<List<HistoryDetail>> historyResponse = callAndRecordErrorLimit(rateLimiter, callRetrier, () -> {
                    rateLimiter.awaitErrorBudget();
                    return esiMarketClient.getHistory(regionId, typeId);
                });
                List<HistoryDetail> historyData = historyResponse.body();
                historyDataToday = historyData.isEmpty()
                        ? new HistoryDetail()
                        : historyData.get(historyData.size() - 1);
                historyCache.store(regionId, typeId, historyDataToday, historyResponse.expires());
            }

            // Single-element lists: max/min of the one best order IS that order's price, so the
            // calculator's existing math is reused unchanged.
            ItemProfitCalculation profit = itemProfitCalculator.calculate(
                    List.of(prices.bestBuy()), List.of(prices.bestSell()), historyDataToday);

            Optional<Item> seededMaster = itemRepository.findById(typeId);
            Item masterItem = seededMaster.isPresent()
                    ? seededMaster.get()
                    : fetchAndSaveMissingMaster(typeId, rateLimiter, callRetrier);
            ItemSnapshot snapshot = new ItemSnapshot(masterItem, syncDate, profit.buyPrice(), profit.sellPrice(),
                    profit.percentageProfit(), historyDataToday.getOrder_count(), historyDataToday.getVolume(), profit.cashFlow(),
                    hub.getSlug());
            itemSnapshotRepository.save(snapshot);
            log.info("Synced type_id {} ({})", typeId, masterItem.getName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while waiting for rate limiter capacity for type_id {}", typeId, e);
            failureCount.incrementAndGet();
        } catch (RuntimeException e) {
            log.error("Failed to sync type_id {}", typeId, e);
            failureCount.incrementAndGet();
        } finally {
            if (acquired) {
                rateLimiter.release();
            }
        }
    }

    /**
     * eve-044: a buy-only type_id's snapshot - best hub-station buy, everything else null. No
     * history call; the only possible ESI call is the eve-038 self-heal of a missing master,
     * which is why this still takes a rate-limiter permit.
     */
    private void saveBuyOnlyTypeId(int typeId, OrderDetail bestBuy, EsiProperties.Hub hub, EsiRateLimiter rateLimiter,
                                   EsiCallRetrier callRetrier, AtomicInteger failureCount, Date syncDate) {
        boolean acquired = false;
        try {
            rateLimiter.acquire();
            acquired = true;
            Optional<Item> seededMaster = itemRepository.findById(typeId);
            Item masterItem = seededMaster.isPresent()
                    ? seededMaster.get()
                    : fetchAndSaveMissingMaster(typeId, rateLimiter, callRetrier);
            itemSnapshotRepository.save(new ItemSnapshot(masterItem, syncDate, bestBuy.getPrice(), null, null,
                    null, null, null, hub.getSlug()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while waiting for rate limiter capacity for type_id {}", typeId, e);
            failureCount.incrementAndGet();
        } catch (RuntimeException e) {
            log.error("Failed to save buy-only snapshot for type_id {}", typeId, e);
            failureCount.incrementAndGet();
        } finally {
            if (acquired) {
                rateLimiter.release();
            }
        }
    }

    /**
     * eve-038 self-heal: a type_id trading at the hub but absent from the Item master (its seed
     * pull failed, or it is newer than the last seed) is fetched from ESI's type detail and saved
     * here, through the same error-budget gating and retries as the history call, instead of
     * being counted as a failure on every sync forever. Any failure propagates to the caller's
     * catch and is counted there; a detail without a name fails loudly (Anti-Fallback) rather
     * than saving a nameless master.
     */
    private Item fetchAndSaveMissingMaster(int typeId, EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier)
            throws InterruptedException {
        EsiResponse<ItemDetail> detailResponse = callAndRecordErrorLimit(rateLimiter, callRetrier, () -> {
            rateLimiter.awaitErrorBudget();
            return esiMarketClient.getItemDetail(typeId);
        });
        ItemDetail detail = detailResponse.body();
        if (detail == null || detail.getName() == null) {
            throw new IllegalStateException("ESI type detail for type_id " + typeId + " has no name - cannot create its Item master");
        }
        Item master = itemRepository.save(new Item(typeId, detail.getName(), detail.getGroup_id(), detail.hangarVolume()));
        log.warn("Item master for type_id {} was missing - fetched '{}' from ESI and saved it", typeId, detail.getName());
        return master;
    }

    /**
     * Calls an ESI endpoint that carries X-Esi-Error-Limit-* feedback, recording that feedback
     * into {@code rateLimiter} on BOTH success and failure (Critical-1 fix). A 420 status is
     * treated as an authoritative "exhausted now" signal regardless of what (if anything) the
     * response's own remain header said, using its own reset window when present or
     * EsiProperties' configured default otherwise - not as an ordinary per-type_id failure that
     * other workers would otherwise keep hammering past.
     */
    private <T> EsiResponse<T> callAndRecordErrorLimit(EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier,
                                                         EsiCallRetrier.Call<T> call) throws InterruptedException {
        try {
            // eve-020: callRetrier retries a transient 429/420 on THIS call a bounded number of
            // times, invoking the second argument (this same header-recording logic) once per
            // retried failed attempt - so every attempt's headers get recorded, not just the
            // final one, matching the Critical-1 discipline this method already followed.
            EsiResponse<T> response = callRetrier.call(call, e -> recordErrorLimitFromException(rateLimiter, e));
            rateLimiter.recordRateLimitHeaders(response.rateLimitHeaders());
            return response;
        } catch (EsiClientException e) {
            recordErrorLimitFromException(rateLimiter, e);
            throw e;
        }
    }

    private void recordErrorLimitFromException(EsiRateLimiter rateLimiter, EsiClientException e) {
        if (e.getStatusCode() != null && e.getStatusCode() == ESI_ERROR_LIMITED_STATUS) {
            int resetSeconds = (e.getRateLimitHeaders() != null && e.getRateLimitHeaders().resetSeconds() != null)
                    ? e.getRateLimitHeaders().resetSeconds()
                    : esiProperties.getConcurrency().getDefaultErrorLimitResetSeconds();
            rateLimiter.recordRateLimitHeaders(new EsiRateLimitHeaders(0, resetSeconds));
            return;
        }
        rateLimiter.recordRateLimitHeaders(e.getRateLimitHeaders());
    }

    /**
     * Calls a market-order-group endpoint (buy/sell orders), recording its independent
     * X-Ratelimit-* / Retry-After feedback into {@code orderRateLimiter} on both success and
     * failure, in addition to its (normally absent, per live verification) error-limit feedback
     * into {@code rateLimiter} - Critical-1 and Critical-2 both apply to this route.
     */
    private <T> EsiResponse<T> callAndRecordOrderLimit(EsiOrderRateLimiter orderRateLimiter, EsiRateLimiter rateLimiter,
                                                         EsiCallRetrier callRetrier, EsiCallRetrier.Call<T> call)
            throws InterruptedException {
        try {
            // eve-020: same bounded retry-on-429/420 as callAndRecordErrorLimit above, with the
            // retried-failure callback recording BOTH header families exactly as the catch block
            // below already does for a non-retried/final failure.
            EsiResponse<T> response = callRetrier.call(call, e -> {
                orderRateLimiter.recordRateLimitHeaders(e.getOrderRateLimitHeaders());
                recordErrorLimitFromException(rateLimiter, e);
            });
            orderRateLimiter.recordRateLimitHeaders(response.orderRateLimitHeaders());
            rateLimiter.recordRateLimitHeaders(response.rateLimitHeaders());
            return response;
        } catch (EsiClientException e) {
            orderRateLimiter.recordRateLimitHeaders(e.getOrderRateLimitHeaders());
            recordErrorLimitFromException(rateLimiter, e);
            throw e;
        }
    }
}
