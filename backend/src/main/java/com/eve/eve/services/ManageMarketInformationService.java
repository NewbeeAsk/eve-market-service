package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.*;
import com.eve.eve.models.dto.ItemProfitDto;
import com.eve.eve.models.dto.ItemProfitsPageDto;
import com.eve.eve.models.dto.SyncRunDto;
import com.eve.eve.models.dto.SyncRunsPageDto;
import com.eve.eve.models.dto.SyncStatusDto;
import com.eve.eve.repositories.ItemSnapshotRepository;
import com.eve.eve.repositories.RegionRepository;
import com.eve.eve.repositories.SyncRunRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
@Service
public class ManageMarketInformationService implements ManageMarketInformationServiceInterface{
    private static final Logger log = LoggerFactory.getLogger(ManageMarketInformationService.class);

    // Get regions => get orders by the region and by type
    private final RegionRepository regionRepository;
    private final ItemSnapshotRepository itemSnapshotRepository;
    private final MarketItemSyncRunner marketItemSyncRunner;
    private final SyncRunRepository syncRunRepository;
    // eve-034: resolves a hub query param's slug against the 5 configured trade hubs - needed
    // both to find the Hub object GetItemIdList/MarketItemSyncRunner.run(hub) requires, and to
    // validate a hub slug coming straight from an HTTP request before starting any work for it.
    private final EsiProperties esiProperties;
    // GetRegionsList() only - out of scope for this task's thread-safety fix, left untouched.
    // GetItemIdList() no longer touches these fields; it delegates to marketItemSyncRunner
    // instead, which is what makes the per-type_id work safe to run concurrently.
    HttpResponse<String> response;
    HttpClient client = HttpClient.newHttpClient();
    HttpRequest requestClient;

    // Single-flight guard for the on-demand/cron market sync: compareAndSet (not a plain
    // if-check) prevents two concurrent callers both observing "not running" and both starting
    // a pull. For GetRegionsList() this still matters because two concurrent runs would corrupt
    // the shared mutable response/requestClient fields above; for GetItemIdList() (delegated to
    // MarketItemSyncRunner, which has no such shared fields) it still matters for a different
    // reason - preventing two full syncs from doing duplicate, overlapping work at once.
    private final AtomicBoolean syncRunning = new AtomicBoolean(false);
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor(
            r -> new Thread(r, "market-sync"));
    private volatile Instant lastSyncCompletedAt;
    private volatile Boolean lastSyncSucceeded;

    // eve-037: rebuilds the precomputed Inter-Hub Trading rows after each sync. Null in the unit
    // tests that build this service by hand (the 5-argument constructor).
    private final InterHubTradeBuilder interHubTradeBuilder;
    // eve-042: flags each item's newest snapshot after a hub sync, for the dashboard. Null in the
    // unit tests that build this service by hand.
    private final SnapshotLatestMarker snapshotLatestMarker;

    public ManageMarketInformationService(RegionRepository regionRepository, ItemSnapshotRepository itemSnapshotRepository,
                                           MarketItemSyncRunner marketItemSyncRunner,
                                           SyncRunRepository syncRunRepository,
                                           EsiProperties esiProperties) {
        this(regionRepository, itemSnapshotRepository, marketItemSyncRunner, syncRunRepository, esiProperties, null, null);
    }

    public ManageMarketInformationService(RegionRepository regionRepository, ItemSnapshotRepository itemSnapshotRepository,
                                           MarketItemSyncRunner marketItemSyncRunner,
                                           SyncRunRepository syncRunRepository,
                                           EsiProperties esiProperties,
                                           InterHubTradeBuilder interHubTradeBuilder) {
        this(regionRepository, itemSnapshotRepository, marketItemSyncRunner, syncRunRepository, esiProperties,
                interHubTradeBuilder, null);
    }

    @Autowired
    public ManageMarketInformationService(RegionRepository regionRepository, ItemSnapshotRepository itemSnapshotRepository,
                                           MarketItemSyncRunner marketItemSyncRunner,
                                           SyncRunRepository syncRunRepository,
                                           EsiProperties esiProperties,
                                           InterHubTradeBuilder interHubTradeBuilder,
                                           SnapshotLatestMarker snapshotLatestMarker) {
        this.regionRepository = regionRepository;
        this.itemSnapshotRepository = itemSnapshotRepository;
        this.marketItemSyncRunner = marketItemSyncRunner;
        this.syncRunRepository = syncRunRepository;
        this.esiProperties = esiProperties;
        this.interHubTradeBuilder = interHubTradeBuilder;
        this.snapshotLatestMarker = snapshotLatestMarker;
    }

    /**
     * Backs GET /market/hubs (eve-034 increment 2): the configured hub list for the frontend's
     * hub selector, in configured order. Deliberately exposes only slug/displayName via HubDto -
     * stationId/regionId are internal sync config, not needed by the frontend and no reason to
     * leak them.
     */
    public List<com.eve.eve.models.dto.HubDto> GetHubs() {
        return esiProperties.getHubs().stream()
                .map(hub -> new com.eve.eve.models.dto.HubDto(hub.getSlug(), hub.getDisplayName()))
                .collect(Collectors.toList());
    }

    /**
     * Starts a market sync (GetItemIdList) for the given hub on a dedicated background thread if
     * none is currently running. See {@link #tryStartSync(Runnable, SyncTriggerType, String)} for
     * the guard this delegates to.
     *
     * @throws UnknownHubException if hubSlug does not match any configured hub
     * @return true if this call started the sync, false if a sync was already running
     */
    public boolean TryStartSync(String hubSlug, SyncTriggerType triggerType) {
        EsiProperties.Hub hub = esiProperties.requireHub(hubSlug);
        return tryStartSync(() -> {
            try {
                GetItemIdList(hub);
            } finally {
                // eve-037: whatever the sync's outcome - a run with a few failed items still saved
                // the rest. Inside the sync task, so the guard stays held until the rows are
                // rebuilt and the daily chain only starts the next hub after that.
                // eve-042: the dashboard's is_latest flags first, for the same reason.
                markLatestSnapshots(hub.getSlug());
                rebuildInterHubTrades();
            }
        }, triggerType, hub.getSlug());
    }

    // Never throws (markLatestSafely logs its own failures).
    void markLatestSnapshots(String hub) {
        if (snapshotLatestMarker != null) {
            snapshotLatestMarker.markLatestSafely(hub);
        }
    }

    // Never throws (rebuildTodaySafely logs its own failures).
    void rebuildInterHubTrades() {
        if (interHubTradeBuilder != null) {
            interHubTradeBuilder.rebuildTodaySafely();
        }
    }

    /**
     * Attempts to start a sync run of {@code work} on a dedicated background thread, guarded so
     * only one sync can run at a time. Package-private so tests can supply a lightweight stand-in
     * for the real (network-bound) GetItemIdList() work instead of making real ESI calls.
     *
     * Persists a SyncRun row (started on CAS success, completed in the finally block below or in
     * the RejectedExecutionException branch) as additive, persistent history alongside the
     * existing volatile-field-based GetSyncStatus() tracking, which this leaves untouched.
     *
     * History-write failures (e.g. a transient Postgres outage) are logged but guaranteed never
     * to leave {@code syncRunning} stuck at true and never to block the actual sync from
     * running - see {@link #persistSyncRunOutcome} for how that's enforced.
     *
     * @return true if this call started the sync, false if a sync was already running
     */
    boolean tryStartSync(Runnable work, SyncTriggerType triggerType, String hub) {
        if (!syncRunning.compareAndSet(false, true)) {
            return false;
        }
        // History-write failures must never affect the guard or block the actual sync from
        // running - the guard/sync functionality matters more than the history feature. If this
        // initial save throws (e.g. Postgres transiently unreachable), log it and proceed with
        // syncRun=null; persistSyncRunOutcome() below is null-guarded so later history writes
        // degrade to "no history row for this run" instead of ever touching syncRunning or
        // propagating.
        SyncRun syncRun;
        try {
            syncRun = syncRunRepository.save(new SyncRun(Instant.now(), triggerType, hub));
        } catch (RuntimeException e) {
            log.error("Failed to persist initial SyncRun row; proceeding with sync without history tracking for this run", e);
            syncRun = null;
        }
        // Lambdas below require an effectively-final capture; syncRun itself can't be one since
        // the RejectedExecutionException branch further down reads it too (outside the lambda).
        final SyncRun capturedSyncRun = syncRun;
        try {
            syncExecutor.execute(() -> {
                boolean succeeded = false;
                try {
                    work.run();
                    succeeded = true;
                } catch (RuntimeException e) {
                    log.error("Market sync failed", e);
                } finally {
                    // Write lastSyncSucceeded and lastSyncCompletedAt BEFORE syncRunning=false (in
                    // that relative order to each other doesn't matter, but both must precede the
                    // syncRunning write) so GetSyncStatus()'s read-syncRunning-then-read-the-rest
                    // order is guaranteed to see this run's fresh outcome, not a stale one.
                    lastSyncSucceeded = succeeded;
                    lastSyncCompletedAt = Instant.now();
                    // persistSyncRunOutcome() never throws, so syncRunning.set(false) below is
                    // unconditional even if the history write inside it fails.
                    persistSyncRunOutcome(capturedSyncRun, succeeded, lastSyncCompletedAt);
                    syncRunning.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            // The CAS above already set syncRunning=true with no other finally to undo it if
            // submission itself fails (e.g. executor shut down) - reset it here so the guard
            // doesn't stay stuck "running" forever, then propagate the rejection to the caller.
            // The SyncRun row saved above would otherwise be stuck looking "still running"
            // forever in the history, since no executor task will ever run to complete it.
            // persistSyncRunOutcome() never throws, so both the guard release and the rethrow
            // below are unconditional even if the history write inside it fails.
            persistSyncRunOutcome(syncRun, false, Instant.now());
            syncRunning.set(false);
            throw e;
        }
        return true;
    }

    /**
     * Records a SyncRun's terminal outcome, tolerating a null {@code syncRun} (the initial
     * history save already failed for this run - see {@link #tryStartSync}) and swallowing any
     * RuntimeException the save itself throws. A transient history-persistence failure is logged
     * (anti-silent-failure) but must never propagate: every caller relies on this method
     * returning normally so it can unconditionally release the single-flight guard right after.
     */
    private void persistSyncRunOutcome(SyncRun syncRun, boolean succeeded, Instant completedAt) {
        if (syncRun == null) {
            return;
        }
        try {
            syncRun.complete(succeeded, completedAt);
            syncRunRepository.save(syncRun);
        } catch (RuntimeException e) {
            log.error("Failed to persist SyncRun completion", e);
        }
    }

    /**
     * Shuts down the dedicated sync executor so it doesn't leak on application shutdown.
     */
    @PreDestroy
    public void shutdown() {
        syncExecutor.shutdownNow();
    }

    /**
     * Reports whether a sync is currently running and when the most recent one finished
     * (success or failure), or null if no sync has completed since the app started.
     */
    public SyncStatusDto GetSyncStatus() {
        // Read syncRunning FIRST, then lastSyncCompletedAt SECOND - the mirror image of the
        // writer's completion order (set lastSyncCompletedAt, then syncRunning=false). This is
        // the standard safe-publication idiom: observing running=false here guarantees the
        // fresh completedAt write (which happened-before it in the writer) is visible too,
        // instead of racing to a stale/null value from before the run finished.
        boolean running = syncRunning.get();
        Instant completedAt = lastSyncCompletedAt;
        Boolean succeeded = lastSyncSucceeded;
        return new SyncStatusDto(running, completedAt == null ? null : completedAt.toString(), succeeded);
    }

    public List<Integer> GetRegionsList() {
        try {
            requestClient = HttpRequest.newBuilder()
                    .uri(new URI("https://esi.evetech.net/v1/universe/regions/?datasource=tranquility"))
                    .header("User-Agent", esiProperties.getUserAgent())
                    .GET()
                    .build();
            response = client.send(requestClient, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        ObjectMapper mapper = new ObjectMapper();
        List<Integer> regionIdList;
        try {
            regionIdList = mapper.readValue(response.body(), new TypeReference<List<Integer>>() {});
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
        try {
            for(Integer id : regionIdList) {
                requestClient = HttpRequest.newBuilder()
                        .uri(new URI("https://esi.evetech.net/v1/universe/regions/" + id + "/?datasource=tranquility&language=en"))
                        .header("User-Agent", esiProperties.getUserAgent())
                        .GET()
                        .build();
                response = client.send(requestClient, HttpResponse.BodyHandlers.ofString());
                RegionDetail regionDetails = mapper.readValue(response.body(), new TypeReference<RegionDetail>() {});
                String description = regionDetails.getDescription() != null ? regionDetails.getDescription().substring(0, Math.min(regionDetails.getDescription().length(), 30)) : "nothing wasn't find";
                Region mappedDetails = new Region(
                        regionDetails.getConstellations(),
                        description,
                        regionDetails.getName(),
                        regionDetails.getRegion_id()
                );
                // regionRepository.save(mappedDetails);
            }
        } catch (URISyntaxException | IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
        return regionIdList;
    }

    /**
     * Delegates the item-pull work to MarketItemSyncRunner (see its Javadoc for the bounded
     * concurrency / backoff / failure-accounting behavior). Kept as a thin delegation so the
     * ManageMarketInformationServiceInterface contract and the single-flight guard in
     * tryStartSync (which calls this via a lambda) stay unchanged.
     */
    public List<OrderDetail> GetItemIdList(EsiProperties.Hub hub) {
        return marketItemSyncRunner.run(hub);
    }

    private static final Map<String, String> SORT_FIELD_MAP = Map.of(
            "spreadPercent", "percentageProfit",
            "dailyCashFlow", "cashFlow"
    );

    private void validateRange(String minParamName, String maxParamName, Double min, Double max) {
        if (min != null && max != null && min > max) {
            throw new InvalidProfitQueryException(minParamName + " must not be greater than " + maxParamName);
        }
    }

    private Sort buildProfitsSort(String sort, String order) {
        if (order != null && !order.equalsIgnoreCase("asc") && !order.equalsIgnoreCase("desc")) {
            throw new InvalidProfitQueryException("order must be asc or desc");
        }
        if (sort == null) {
            return Sort.by("id").ascending();
        }
        String entityField = SORT_FIELD_MAP.get(sort);
        if (entityField == null) {
            throw new InvalidProfitQueryException("sort must be one of " + SORT_FIELD_MAP.keySet());
        }
        boolean descending = order != null && order.equalsIgnoreCase("desc");
        Sort primarySort = descending ? Sort.by(entityField).descending() : Sort.by(entityField).ascending();
        return primarySort.and(Sort.by("id").ascending());
    }

    /**
     * @throws UnknownHubException if hub does not match any configured hub
     */
    public ItemProfitsPageDto GetItemProfits(int page, int size, String q, String sort, String order,
                                              Double buyPriceMin, Double buyPriceMax,
                                              Double sellPriceMin, Double sellPriceMax,
                                              Double spreadPercentMin, Double spreadPercentMax,
                                              Double cashFlowMin, Double cashFlowMax, String hub) {
        esiProperties.requireHub(hub);
        Sort sortSpec = buildProfitsSort(sort, order);
        validateRange("buyPriceMin", "buyPriceMax", buyPriceMin, buyPriceMax);
        validateRange("sellPriceMin", "sellPriceMax", sellPriceMin, sellPriceMax);
        validateRange("spreadPercentMin", "spreadPercentMax", spreadPercentMin, spreadPercentMax);
        validateRange("cashFlowMin", "cashFlowMax", cashFlowMin, cashFlowMax);
        Pageable pageable = PageRequest.of(page, size, sortSpec);
        String trimmedQ = q == null ? null : q.strip();
        Specification<ItemSnapshot> spec = ItemProfitSpecifications.build(hub, trimmedQ, buyPriceMin, buyPriceMax,
                sellPriceMin, sellPriceMax, spreadPercentMin, spreadPercentMax, cashFlowMin, cashFlowMax);
        Page<ItemSnapshot> snapshotPage = itemSnapshotRepository.findAll(spec, pageable);
        List<ItemProfitDto> content = snapshotPage.getContent().stream()
                .map(s -> new ItemProfitDto(s.getItem().getType_id(), s.getItem().getName(),
                        s.getBuyPrice(), s.getSellPrice(), s.getPercentageProfit(), s.getCashFlow()))
                .collect(Collectors.toList());
        return new ItemProfitsPageDto(content, snapshotPage.getNumber(), snapshotPage.getSize(), snapshotPage.getTotalElements());
    }

    private static SyncRunDto toSyncRunDto(SyncRun syncRun) {
        Instant completedAt = syncRun.getCompletedAt();
        Long durationMillis = completedAt == null
                ? null
                : completedAt.toEpochMilli() - syncRun.getStartedAt().toEpochMilli();
        return new SyncRunDto(
                syncRun.getId(),
                syncRun.getStartedAt().toString(),
                completedAt == null ? null : completedAt.toString(),
                durationMillis,
                syncRun.getSucceeded(),
                syncRun.getTriggerType().name(),
                syncRun.getHub()
        );
    }

    public SyncRunsPageDto GetSyncHistory(int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        Page<SyncRun> syncRunPage = syncRunRepository.findAllByOrderByStartedAtDesc(pageable);
        List<SyncRunDto> content = syncRunPage.getContent().stream()
                .map(ManageMarketInformationService::toSyncRunDto)
                .collect(Collectors.toList());
        return new SyncRunsPageDto(content, syncRunPage.getNumber(), syncRunPage.getSize(), syncRunPage.getTotalElements());
    }
}
