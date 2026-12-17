package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hand-written test double for EsiMarketClient: fakes the external ESI HTTP boundary itself
 * (legitimate per the Anti-Mock rule - no mocking framework, and nothing about the orchestration
 * logic under test in ManageMarketInformationService is faked). Returns deterministic,
 * type_id-correlated data so tests can prove no cross-thread corruption, and tracks concurrent
 * getHistory() calls so tests can prove the configured concurrency cap is respected.
 *
 * eve-034 sync speedup: MarketItemSyncRunner no longer calls getBuyOrders/getSellOrders/
 * getMarketTypeIds per type_id - it walks the bulk region order book via getRegionOrders(). The
 * constructor's typeIdsByPage now means "which type_ids have orders on that order-book page":
 * each listed type_id gets a default hub-station (60003760) buy order at price=typeId and sell
 * order at price=typeId*2 on that page (or the per-type_id buy/sell overrides below, stamped with
 * the type_id), and X-Pages is the highest page number configured (including failingPages).
 *
 * eve-031: this concurrency/retry/failure-override tracking used to live on getItemDetail(),
 * which MarketItemSyncRunner called as the first of 4 per-type_id calls. It no longer calls
 * getItemDetail() at all (Item is now a seeded static master, not fetched per sync run), so this
 * mechanism moved here, to getHistory() - still the last of a type_id's (now 3) calls, still
 * gated through the identical callAndRecordErrorLimit path getItemDetail() used.
 */
class FakeEsiMarketClient implements EsiMarketClient {

    private final Map<Integer, List<Integer>> typeIdsByPage;
    private final Set<Integer> failingTypeIds;
    private final Set<Integer> failingPages;
    private final long simulatedCallDelayMillis;
    private final EsiRateLimitHeaders headers;
    private final AtomicInteger concurrentHistoryCalls = new AtomicInteger(0);
    private final AtomicInteger peakConcurrentHistoryCalls = new AtomicInteger(0);
    // Per-type_id history override, set via withHistoryOverride(): lets a test prove
    // MarketItemSyncRunner picks the LAST entry of a multi-day history list (or the
    // empty-history default) without changing every other test's call sites/behavior.
    private final Map<Integer, List<HistoryDetail>> historyOverridesByTypeId = new ConcurrentHashMap<>();
    // The following overrides let tests isolate specific Critical-1/2 and High-3/4 fixes
    // (exact exception thrown for a type_id's history call, a type_id-specific success-path
    // header reading, and a page-fetch-specific header reading distinct from the type_id calls'
    // shared `headers` field) without disturbing every other test's simple constructor usage.
    private final Map<Integer, EsiClientException> historyFailureOverridesByTypeId = new ConcurrentHashMap<>();
    // eve-020 retry-test support: a type_id with a non-zero remaining count here throws
    // historyRetryableFailureByTypeId's exception and decrements, until exhausted, then falls
    // through to the normal success path (or the permanent-failure override above, if also set).
    private final Map<Integer, AtomicInteger> historyFailuresRemainingByTypeId = new ConcurrentHashMap<>();
    private final Map<Integer, EsiClientException> historyRetryableFailureByTypeId = new ConcurrentHashMap<>();
    private final Map<Integer, RuntimeException> historyGenericFailureOverridesByTypeId = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicInteger> historyCallCountByTypeId = new ConcurrentHashMap<>();
    // eve-020 HIGH-1 proof: records WHEN each getHistory() attempt for a type_id actually fired,
    // so a test can measure the gap BETWEEN two attempts directly - proving the retry itself was
    // gated/delayed, rather than inferring it from run()'s total elapsed time (which a LATER,
    // unrelated call's own pre-existing gating could satisfy even if the retry itself raced ahead
    // ungated - exactly the bug this fix closes).
    private final Map<Integer, java.util.concurrent.CopyOnWriteArrayList<Long>> historyCallTimestampsNanosByTypeId =
            new ConcurrentHashMap<>();
    // eve-020 HIGH-2 (moved to the bulk order book by the eve-034 sync speedup): retry-test
    // support for the market-order route, now keyed by order-book PAGE instead of type_id.
    private final Map<Integer, AtomicInteger> regionOrdersFailuresRemainingByPage = new ConcurrentHashMap<>();
    private final Map<Integer, EsiClientException> regionOrdersRetryableFailureByPage = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicInteger> regionOrdersCallCountByPage = new ConcurrentHashMap<>();
    // Extra fully-formed orders (type_id already set) appended to a page, e.g. to spread one
    // type_id's orders across several pages and prove best-price folding across pages.
    private final Map<Integer, List<OrderDetail>> extraOrdersByPage = new ConcurrentHashMap<>();
    private volatile boolean omitPagesHeader = false;
    private final Map<Integer, EsiRateLimitHeaders> historyHeaderOverridesByTypeId = new ConcurrentHashMap<>();
    private volatile EsiRateLimitHeaders pageHeadersOverride;
    private final AtomicInteger interruptedCallCount = new AtomicInteger(0);
    // eve-032: lets a test force an empty buy/sell-orders response for a type_id, proving
    // MarketItemSyncRunner skips the snapshot (no fabricated DEFAULT_PRICE=1.0 data) instead of
    // calculating garbage profit numbers from an empty order list.
    private final Map<Integer, List<OrderDetail>> buyOrdersOverridesByTypeId = new ConcurrentHashMap<>();
    private final Map<Integer, List<OrderDetail>> sellOrdersOverridesByTypeId = new ConcurrentHashMap<>();
    // eve-034: records every regionId MarketItemSyncRunner passed to getRegionOrders(), so a
    // test can prove a non-default hub's regionId (not a hardcoded one) was actually used for the
    // order-book fetch - typeIdsByPage above is keyed purely by page, so regionId itself has no
    // other observable effect on this fake's behavior.
    private final java.util.concurrent.CopyOnWriteArrayList<Integer> capturedRegionOrdersRegionIds =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    // eve-038: type detail for the sync's self-heal of a missing Item master. A type_id with no
    // entry here makes getItemDetail() fail like a permanently broken ESI call.
    private final Map<Integer, ItemDetail> itemDetailsByTypeId = new ConcurrentHashMap<>();
    private final AtomicInteger itemDetailCallCount = new AtomicInteger(0);

    void withItemDetail(int typeId, String name, Integer groupId) {
        itemDetailsByTypeId.put(typeId, new ItemDetail(name, typeId, groupId));
    }

    int itemDetailCallCount() {
        return itemDetailCallCount.get();
    }

    FakeEsiMarketClient(Map<Integer, List<Integer>> typeIdsByPage, Set<Integer> failingTypeIds,
                         Set<Integer> failingPages, long simulatedCallDelayMillis, EsiRateLimitHeaders headers) {
        this.typeIdsByPage = typeIdsByPage;
        this.failingTypeIds = failingTypeIds;
        this.failingPages = failingPages;
        this.simulatedCallDelayMillis = simulatedCallDelayMillis;
        this.headers = headers;
    }

    int peakConcurrentHistoryCalls() {
        return peakConcurrentHistoryCalls.get();
    }

    void withHistoryOverride(int typeId, List<HistoryDetail> history) {
        historyOverridesByTypeId.put(typeId, history);
    }

    void withHistoryFailure(int typeId, EsiClientException exception) {
        historyFailureOverridesByTypeId.put(typeId, exception);
    }

    /** eve-020: typeId's getHistory() throws exceptionPerFailure exactly failTimes times,
     * then falls through to the normal success path (proving a retry wrapper recovers). */
    void withHistoryFailuresThenSuccess(int typeId, int failTimes, EsiClientException exceptionPerFailure) {
        historyFailuresRemainingByTypeId.put(typeId, new AtomicInteger(failTimes));
        historyRetryableFailureByTypeId.put(typeId, exceptionPerFailure);
    }

    /** eve-020: typeId's getHistory() always throws this non-EsiClientException
     * RuntimeException, proving such a failure is never retried (no retry wrapper can even
     * catch a type it doesn't declare). */
    void withHistoryGenericFailure(int typeId, RuntimeException exception) {
        historyGenericFailureOverridesByTypeId.put(typeId, exception);
    }

    // eve-039: the Expires every history response carries (null = none, so nothing is cached).
    private volatile java.time.Instant historyExpires;

    void withHistoryExpires(java.time.Instant expires) {
        this.historyExpires = expires;
    }

    int historyCallCount(int typeId) {
        return historyCallCountByTypeId.getOrDefault(typeId, new AtomicInteger(0)).get();
    }

    List<Long> historyCallTimestampsNanos(int typeId) {
        return historyCallTimestampsNanosByTypeId.getOrDefault(typeId, new java.util.concurrent.CopyOnWriteArrayList<>());
    }

    /** eve-020 HIGH-2: order-book page {@code page} throws exceptionPerFailure exactly failTimes
     * times, then falls through to the normal success path. */
    void withRegionOrdersFailuresThenSuccess(int page, int failTimes, EsiClientException exceptionPerFailure) {
        regionOrdersFailuresRemainingByPage.put(page, new AtomicInteger(failTimes));
        regionOrdersRetryableFailureByPage.put(page, exceptionPerFailure);
    }

    int regionOrdersCallCount(int page) {
        return regionOrdersCallCountByPage.getOrDefault(page, new AtomicInteger(0)).get();
    }

    /** Appends fully-formed orders (type_id already set, e.g. via OrderDetail.forType) to a page. */
    void withExtraOrdersOnPage(int page, List<OrderDetail> orders) {
        extraOrdersByPage.put(page, orders);
    }

    /** Makes every order-book page omit X-Pages (a response shape ESI never sends on this route). */
    void withoutPagesHeader() {
        omitPagesHeader = true;
    }

    /** eve-032: typeId's buy side on the order book is this (possibly empty) list instead of the
     * default single-order fixture. */
    void withBuyOrdersOverride(int typeId, List<OrderDetail> orders) {
        buyOrdersOverridesByTypeId.put(typeId, orders);
    }

    /** eve-032: typeId's sell side on the order book is this (possibly empty) list instead of
     * the default single-order fixture. */
    void withSellOrdersOverride(int typeId, List<OrderDetail> orders) {
        sellOrdersOverridesByTypeId.put(typeId, orders);
    }

    void withPageRateLimitHeaders(EsiRateLimitHeaders headers) {
        this.pageHeadersOverride = headers;
    }

    // getHistory is always the LAST of a type_id's calls in production, so this lets a test
    // prove a type_id can fully complete (its earlier calls stay healthy) while still leaving
    // a terminal low reading recorded for whichever type_id is processed next.
    void withHistoryRateLimitHeaders(int typeId, EsiRateLimitHeaders headers) {
        historyHeaderOverridesByTypeId.put(typeId, headers);
    }

    int interruptedCallCount() {
        return interruptedCallCount.get();
    }

    List<Integer> capturedRegionOrdersRegionIds() {
        return capturedRegionOrdersRegionIds;
    }

    @Override
    public EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page) {
        capturedRegionOrdersRegionIds.add(regionId);
        regionOrdersCallCountByPage.computeIfAbsent(page, k -> new AtomicInteger(0)).incrementAndGet();
        AtomicInteger remaining = regionOrdersFailuresRemainingByPage.get(page);
        if (remaining != null && remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw regionOrdersRetryableFailureByPage.get(page);
        }
        if (failingPages.contains(page)) {
            throw new EsiClientException("simulated ESI failure for page " + page, new RuntimeException());
        }
        List<OrderDetail> orders = new java.util.ArrayList<>();
        for (int typeId : typeIdsByPage.getOrDefault(page, List.of())) {
            List<OrderDetail> buys = buyOrdersOverridesByTypeId.getOrDefault(typeId,
                    List.of(new OrderDetail((double) typeId, "60003760", "region", true)));
            List<OrderDetail> sells = sellOrdersOverridesByTypeId.getOrDefault(typeId,
                    List.of(new OrderDetail(typeId * 2.0, "60003760", "region", false)));
            buys.forEach(o -> orders.add(OrderDetail.forType(typeId, o.getPrice(), o.getLocation_id(), true)));
            sells.forEach(o -> orders.add(OrderDetail.forType(typeId, o.getPrice(), o.getLocation_id(), false)));
        }
        orders.addAll(extraOrdersByPage.getOrDefault(page, List.of()));
        EsiRateLimitHeaders effectiveHeaders = pageHeadersOverride != null ? pageHeadersOverride : headers;
        return new EsiResponse<>(orders, effectiveHeaders, null, omitPagesHeader ? null : pageCount());
    }

    private int pageCount() {
        int max = 1;
        for (int page : typeIdsByPage.keySet()) max = Math.max(max, page);
        for (int page : failingPages) max = Math.max(max, page);
        for (int page : extraOrdersByPage.keySet()) max = Math.max(max, page);
        return max;
    }

    @Override
    public EsiResponse<ItemDetail> getItemDetail(int typeId) {
        // eve-038: called only for a type_id whose Item master is missing (sync self-heal).
        itemDetailCallCount.incrementAndGet();
        ItemDetail detail = itemDetailsByTypeId.get(typeId);
        if (detail == null) {
            throw new EsiClientException("type detail unavailable for type_id " + typeId, null, 404, headers, null);
        }
        return new EsiResponse<>(detail, headers);
    }

    // eve-034 sync speedup: the sync no longer makes per-type_id order calls at all - any call
    // here would be a regression back to the ~39,400-call path, so fail loudly.
    @Override
    public EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("MarketItemSyncRunner must use getRegionOrders, not per-type_id getBuyOrders");
    }

    @Override
    public EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("MarketItemSyncRunner must use getRegionOrders, not per-type_id getSellOrders");
    }

    @Override
    public EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId) {
        historyCallCountByTypeId.computeIfAbsent(typeId, k -> new AtomicInteger(0)).incrementAndGet();
        historyCallTimestampsNanosByTypeId
                .computeIfAbsent(typeId, k -> new java.util.concurrent.CopyOnWriteArrayList<>())
                .add(System.nanoTime());
        RuntimeException genericFailure = historyGenericFailureOverridesByTypeId.get(typeId);
        if (genericFailure != null) {
            throw genericFailure;
        }
        AtomicInteger remaining = historyFailuresRemainingByTypeId.get(typeId);
        if (remaining != null && remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw historyRetryableFailureByTypeId.get(typeId);
        }
        EsiClientException failureOverride = historyFailureOverridesByTypeId.get(typeId);
        if (failureOverride != null) {
            throw failureOverride;
        }
        if (failingTypeIds.contains(typeId)) {
            throw new EsiClientException("simulated ESI failure for type_id " + typeId, new RuntimeException());
        }
        int inFlight = concurrentHistoryCalls.incrementAndGet();
        peakConcurrentHistoryCalls.getAndUpdate(prev -> Math.max(prev, inFlight));
        sleepSilently();
        concurrentHistoryCalls.decrementAndGet();
        List<HistoryDetail> history = historyOverridesByTypeId.getOrDefault(typeId,
                List.of(new HistoryDetail((double) typeId, 0.0, 0.0, 1, 1.0, new Date())));
        EsiRateLimitHeaders effectiveHeaders = historyHeaderOverridesByTypeId.getOrDefault(typeId, headers);
        return new EsiResponse<>(history, effectiveHeaders, null, null, historyExpires);
    }

    // eve-022: MarketItemSyncRunnerTest never exercises the market-group-tree calls - they're a
    // wholly separate (unrelated) read path backed by its own FakeMarketGroupEsiMarketClient test
    // double. These overrides exist only so this class still satisfies the EsiMarketClient
    // interface after the two new methods were added to it.
    @Override
    public EsiResponse<List<Integer>> getMarketGroupIds() {
        throw new UnsupportedOperationException("not used by MarketItemSyncRunnerTest");
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId) {
        throw new UnsupportedOperationException("not used by MarketItemSyncRunnerTest");
    }

    @Override
    public EsiResponse<List<UniverseName>> getNames(List<Long> ids) {
        throw new UnsupportedOperationException("not used by FakeEsiMarketClient's tests");
    }

    @Override
    public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
        throw new UnsupportedOperationException("not used by MarketItemSyncRunnerTest - that's ItemMasterSeederTest's FakeUniverseEsiMarketClient");
    }

    private void sleepSilently() {
        if (simulatedCallDelayMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(simulatedCallDelayMillis);
        } catch (InterruptedException ignored) {
            interruptedCallCount.incrementAndGet();
            Thread.currentThread().interrupt();
        }
    }
}
