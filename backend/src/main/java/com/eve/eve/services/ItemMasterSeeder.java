package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.repositories.ItemRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One-time, idempotent startup seeder that populates the Item master table (eve-031: Item is now
 * a static master row keyed by type_id, no longer a price/history snapshot) from ESI's FULL
 * universe/types list (ALL type_ids, published or not - unlike the market-types list
 * MarketItemSyncRunner pulls, which only covers types actually trading in the configured region).
 * Nothing else populates Item in the new schema, so without this seeder MarketItemSyncRunner's
 * findById(typeId) lookups would always miss.
 *
 * eve-038: idempotent by reconciliation - each run pulls only the universe type_ids that are not
 * yet in the table (previously a single count() > 0 check skipped the whole seed, so type_ids that
 * failed in the first seed were never retried). Reuses the EXACT SAME EsiRateLimiter/EsiCallRetrier gating
 * discipline MarketItemSyncRunner already uses (fresh instances per run, gating INSIDE the
 * retried lambda on every attempt, not just the first - see EsiCallRetrier's class Javadoc for why
 * that matters) rather than inventing a different rate-limiting approach for this one-off call.
 * The real seed work is dispatched to a dedicated background thread from onApplicationReady() so
 * a multi-minute (~55-page, ~55,000-type_id) seed never blocks the app from becoming ready.
 */
@Component
public class ItemMasterSeeder {
    private static final Logger log = LoggerFactory.getLogger(ItemMasterSeeder.class);
    private static final int ESI_ERROR_LIMITED_STATUS = 420;
    // Mirrors MarketItemSyncRunner's SHUTDOWN_GRACE_PERIOD_MILLIS: bounded grace period
    // (Anti-Unbounded-Loop rule) for interrupted workers to actually stop after shutdownNow().
    private static final long SHUTDOWN_GRACE_PERIOD_MILLIS = 5000;

    private final EsiMarketClient esiMarketClient;
    private final ItemRepository itemRepository;
    private final EsiProperties esiProperties;
    private final ExecutorService seedExecutor =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "item-master-seeder"));

    public ItemMasterSeeder(EsiMarketClient esiMarketClient, ItemRepository itemRepository, EsiProperties esiProperties) {
        this.esiMarketClient = esiMarketClient;
        this.itemRepository = itemRepository;
        this.esiProperties = esiProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent event) {
        // Gate lives here, not in seedOnStartup(): esi.universe.seed-enabled=false (set in test
        // properties) must stop a real seed from ever being dispatched when a @SpringBootTest
        // boots a full context, without touching seedOnStartup()'s own test-facing entry point
        // (ItemMasterSeederTest calls that directly, bypassing this listener entirely).
        if (!esiProperties.getUniverse().isSeedEnabled()) {
            log.info("Universe seed disabled via config - skipping");
            return;
        }
        // Dispatched to a dedicated background thread (Review Focus: a multi-minute seed must
        // never block the app from becoming ready) - this listener itself returns immediately.
        seedExecutor.execute(this::seedOnStartup);
    }

    @PreDestroy
    public void shutdown() {
        seedExecutor.shutdownNow();
    }

    // Package-visible test seam: lets ItemMasterSeederTest call the synchronous seeding logic
    // directly, without waiting on/asserting against the background executor's own scheduling.
    void seedOnStartup() {
        // eve-038: reconcile, not all-or-nothing. The old "skip if count() > 0" check meant any
        // type_id whose detail pull failed during the very first seed was never retried, so
        // ordinary market items (e.g. 5MN Microwarpdrive I) stayed missing and failed every sync.
        // Now every startup diffs ESI's universe list against the table and pulls only the gap.
        EsiRateLimiter rateLimiter = new EsiRateLimiter(esiProperties.getConcurrency());
        EsiCallRetrier callRetrier = new EsiCallRetrier(esiProperties.getConcurrency());
        List<Integer> universeTypeIds = fetchAllUniverseTypeIds(rateLimiter);
        Set<Integer> existing = new HashSet<>(itemRepository.findAllTypeIds());
        List<Integer> missing = universeTypeIds.stream()
                .filter(typeId -> !existing.contains(typeId))
                .distinct()
                .toList();
        if (missing.isEmpty()) {
            log.info("Item master is complete: all {} universe type_ids present", universeTypeIds.size());
        } else {
            log.info("Item master reconcile: {} universe type_ids, {} already present, seeding {} missing",
                    universeTypeIds.size(), universeTypeIds.size() - missing.size(), missing.size());
            int failed = pullAll(missing, typeId -> seedOneTypeId(typeId, rateLimiter, callRetrier));
            log.info("Item master seed complete: {} seeded, {} failed, out of {} missing type_ids",
                    missing.size() - failed, failed, missing.size());
        }
        backfillPackagedVolumes(rateLimiter, callRetrier);
    }

    /**
     * eve-043: rows seeded before the packaged_volume column existed have it null. Pull their
     * detail again - the same /universe/types/{id} call the seed makes - and store only the
     * volume. Traded types come first (see findTypeIdsWithoutPackagedVolume); a failed row stays
     * null and is retried on the next startup.
     */
    private void backfillPackagedVolumes(EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier) {
        List<Integer> withoutVolume = itemRepository.findTypeIdsWithoutPackagedVolume();
        if (withoutVolume.isEmpty()) {
            return;
        }
        log.info("Item master: backfilling packaged_volume for {} type_ids", withoutVolume.size());
        int failed = pullAll(withoutVolume, typeId -> {
            ItemDetail detail = fetchDetail(typeId, rateLimiter, callRetrier);
            itemRepository.updatePackagedVolume(typeId, detail.hangarVolume());
        });
        log.info("Item master packaged_volume backfill complete: {} updated, {} failed",
                withoutVolume.size() - failed, failed);
    }

    private interface TypeIdPull {
        void pull(int typeId) throws InterruptedException;
    }

    /** Runs pull for every type_id on a bounded pool and returns how many failed. */
    private int pullAll(List<Integer> typeIds, TypeIdPull pull) {
        ExecutorService pullExecutor = Executors.newFixedThreadPool(esiProperties.getConcurrency().getMaxConcurrentTypeIdPulls());
        AtomicInteger failureCount = new AtomicInteger(0);
        for (Integer typeId : typeIds) {
            pullExecutor.execute(() -> {
                try {
                    pull.pull(typeId);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.error("Interrupted while waiting for rate limiter capacity for type_id {}", typeId, e);
                    failureCount.incrementAndGet();
                } catch (RuntimeException e) {
                    log.error("Failed to pull Item master detail for type_id {}", typeId, e);
                    failureCount.incrementAndGet();
                }
            });
        }
        pullExecutor.shutdown();
        awaitPullsFinished(pullExecutor);
        return failureCount.get();
    }

    /**
     * No retry on the page-list fetch itself (unlike the per-type_id detail calls below), just a
     * direct call with its response's (or failing attempt's) rate-limit headers recorded into
     * rateLimiter before propagating any failure.
     *
     * eve-034 sync speedup: the page count comes from page 1's X-Pages header, not a hardcoded
     * esi.universe.page-end - that value had already drifted (54 configured vs 55 live on
     * 2026-12-14), silently leaving a whole page of type_ids out of the master table. A missing
     * X-Pages fails loudly (Anti-Fallback) rather than guessing "1 page".
     */
    private List<Integer> fetchAllUniverseTypeIds(EsiRateLimiter rateLimiter) {
        EsiResponse<List<Integer>> firstPage = fetchUniverseTypeIdPage(1, rateLimiter);
        Integer pageCount = firstPage.pages();
        if (pageCount == null) {
            throw new IllegalStateException("ESI universe/types returned no X-Pages header - cannot know how many pages to fetch");
        }
        List<Integer> typeIds = new ArrayList<>(firstPage.body());
        for (int page = 2; page <= pageCount; page++) {
            typeIds.addAll(fetchUniverseTypeIdPage(page, rateLimiter).body());
        }
        return typeIds;
    }

    private EsiResponse<List<Integer>> fetchUniverseTypeIdPage(int page, EsiRateLimiter rateLimiter) {
        try {
            EsiResponse<List<Integer>> response = esiMarketClient.getUniverseTypeIds(page);
            rateLimiter.recordRateLimitHeaders(response.rateLimitHeaders());
            return response;
        } catch (EsiClientException e) {
            recordErrorLimitFromException(rateLimiter, e);
            throw e;
        }
    }

    /**
     * Mirrors MarketItemSyncRunner.pullAndSaveTypeId's gating discipline exactly: acquire() can
     * throw without taking a permit, so release() must only run when acquired is true.
     * awaitErrorBudget()/the retried call both live INSIDE the lambda passed to callRetrier, so
     * every attempt - including every retry - passes through the same limiter check, not just
     * the first (the eve-020 code-review fix this project's CLAUDE.md documents).
     */
    private void seedOneTypeId(int typeId, EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier) throws InterruptedException {
        ItemDetail detail = fetchDetail(typeId, rateLimiter, callRetrier);
        itemRepository.save(new Item(typeId, detail.getName(), detail.getGroup_id(), detail.hangarVolume()));
    }

    private ItemDetail fetchDetail(int typeId, EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier) throws InterruptedException {
        boolean acquired = false;
        try {
            rateLimiter.acquire();
            acquired = true;
            EsiResponse<ItemDetail> response = callAndRecordErrorLimit(rateLimiter, callRetrier, () -> {
                rateLimiter.awaitErrorBudget();
                return esiMarketClient.getItemDetail(typeId);
            });
            return response.body();
        } finally {
            if (acquired) {
                rateLimiter.release();
            }
        }
    }

    /** Mirrors MarketItemSyncRunner.callAndRecordErrorLimit exactly: records rateLimiter headers
     * on BOTH success and every retried/final failure, before propagating any failure. */
    private <T> EsiResponse<T> callAndRecordErrorLimit(EsiRateLimiter rateLimiter, EsiCallRetrier callRetrier,
                                                         EsiCallRetrier.Call<T> call) throws InterruptedException {
        try {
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
     * Mirrors MarketItemSyncRunner.awaitPullsFinished/awaitShutdownNowTermination exactly:
     * bounded by esiProperties.concurrency.maxSyncDurationMillis (Anti-Unbounded-Loop rule), then
     * stops remaining workers via shutdownNow() and waits (bounded) for them to actually notice
     * the interrupt before returning/throwing on timeout or interruption.
     */
    private void awaitPullsFinished(ExecutorService pullExecutor) {
        boolean finishedInTime;
        try {
            finishedInTime = pullExecutor.awaitTermination(
                    esiProperties.getConcurrency().getMaxSyncDurationMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            pullExecutor.shutdownNow();
            awaitShutdownNowTermination(pullExecutor);
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for item master seed type_id pulls to finish", e);
        }
        if (!finishedInTime) {
            pullExecutor.shutdownNow();
            awaitShutdownNowTermination(pullExecutor);
            throw new RuntimeException("Item master seed timed out after "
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
}
