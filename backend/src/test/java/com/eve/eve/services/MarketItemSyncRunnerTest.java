package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exercises MarketItemSyncRunner.run() against a hand-written FakeEsiMarketClient (Anti-Mock
 * rule: fakes the external ESI HTTP boundary itself, which is what EsiMarketClient was extracted
 * for in step 1 - no real network calls, and nothing about the orchestration logic under test is
 * faked). ItemRepository/ItemSnapshotRepository are mocked because they are thin JPA persistence
 * ports (collaborators, not the logic under test), the same pattern already used for
 * ManageMarketInformationService itself in SchedulingConfigurationTest.
 *
 * eve-031: Item is now a static master, looked up by findById(typeId) rather than built from
 * ESI's getItemDetail() response - so every happy-path test needs itemRepository.findById()
 * stubbed to return a master (mockItemRepositoryWithMastersForAnyTypeId()), and all assertions
 * that used to capture an Item saved via itemRepository now capture an ItemSnapshot saved via
 * itemSnapshotRepository instead.
 */
class MarketItemSyncRunnerTest {

    // eve-034: run() now takes the resolved hub explicitly rather than reading a singular
    // esiProperties.regionId/tradeHubStationId - every test below exercises the jita hub
    // (station 60003760, matching every OrderDetail fixture's hardcoded location_id literal
    // below; region 10000002, unused by FakeEsiMarketClient but kept consistent with production).
    private static final EsiProperties.Hub JITA_HUB = new EsiProperties.Hub("jita", "Jita", 60003760L, 10000002);

    private EsiProperties properties(int maxConcurrent) {
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setMaxConcurrentTypeIdPulls(maxConcurrent);
        properties.getConcurrency().setErrorLimitRemainThreshold(0);
        properties.getConcurrency().setBackoffPauseMillis(1);
        properties.getConcurrency().setMaxBackoffIterations(1);
        properties.getConcurrency().setMaxSyncDurationMillis(60_000);
        // Zero by default so every pre-existing test below keeps today's exact
        // zero-retry-on-individual-call behavior unchanged; only the eve-020 retry tests
        // override these explicitly to exercise the new retry path.
        properties.getConcurrency().setMaxCallRetries(0);
        properties.getConcurrency().setCallRetryBackoffMillis(1);
        return properties;
    }

    /**
     * A master Item exists for ANY type_id asked about, named/grouped deterministically off the
     * type_id so assertions can derive the expected values without a separate fixture map.
     */
    private ItemRepository mockItemRepositoryWithMastersForAnyTypeId() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findById(any())).thenAnswer(invocation -> {
            int typeId = invocation.getArgument(0);
            return Optional.of(new Item(typeId, "Item-" + typeId, typeId + 1000));
        });
        return itemRepository;
    }

    @Test
    void run_persistsOneItemPerTypeId_acrossEveryOrderBookPage() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2), 2, List.of(3)),
                Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        List<com.eve.eve.models.OrderDetail> result = runner.run(JITA_HUB);

        assertThat(result).isEmpty();
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(3)).save(captor.capture());
        List<ItemSnapshot> saved = captor.getAllValues();
        assertThat(saved).extracting(s -> s.getItem().getType_id()).containsExactlyInAnyOrder(1, 2, 3);
        ItemSnapshot snapshot1 = saved.stream().filter(s -> s.getItem().getType_id() == 1).findFirst().orElseThrow();
        assertThat(snapshot1.getItem().getName()).isEqualTo("Item-1");
        assertThat(snapshot1.getBuyPrice()).isEqualTo(1.0);
        assertThat(snapshot1.getSellPrice()).isEqualTo(2.0);
        assertThat(snapshot1.getPercentageProfit()).isEqualTo(100.0);
        assertThat(snapshot1.getCashFlow()).isEqualTo(1.0);
    }

    @Test
    void run_continuesAndStillSavesOtherTypeIds_whenOneTypeIdFails() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2, 3)),
                Set.of(2), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 3");

        verify(itemSnapshotRepository, times(2)).save(any());
    }

    @Test
    void run_throwsAndSavesNothing_whenAnOrderBookPageFetchFails() {
        // eve-034 sync speedup: a partial order book would quietly save wrong best prices, so a
        // page that still fails after retries fails the WHOLE hub run before any snapshot is saved.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)),
                Set.of(), Set.of(2), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        assertThatThrownBy(() -> runner.run(JITA_HUB)).isInstanceOf(EsiClientException.class);
        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(0);
    }

    @Test
    void run_fetchesEveryPageReportedByXPages_andKeepsTheBestHubPricesAcrossPages() {
        // eve-034 sync speedup: type_id 1's orders are spread over pages 1 and 3 (X-Pages = 3);
        // the best buy is the HIGHEST hub-station buy (1.5 on page 3, beating 1.0 on page 1 and
        // 0.5 on page 3) and the best sell the LOWEST hub-station sell (1.8 on page 3, beating
        // 2.0 on page 1) - regardless of which page or parallel fetch delivered them.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withExtraOrdersOnPage(3, List.of(
                com.eve.eve.models.OrderDetail.forType(1, 1.5, "60003760", true),
                com.eve.eve.models.OrderDetail.forType(1, 0.5, "60003760", true),
                com.eve.eve.models.OrderDetail.forType(1, 1.8, "60003760", false),
                com.eve.eve.models.OrderDetail.forType(1, 0.1, "60003999", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        assertThat(fakeClient.regionOrdersCallCount(1)).isEqualTo(1);
        assertThat(fakeClient.regionOrdersCallCount(2)).isEqualTo(1);
        assertThat(fakeClient.regionOrdersCallCount(3)).isEqualTo(1);
        assertThat(fakeClient.regionOrdersCallCount(4)).isEqualTo(0);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getBuyPrice()).isEqualTo(1.5);
        assertThat(captor.getValue().getSellPrice()).isEqualTo(1.8);
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
    }

    @Test
    void run_failsLoudlyAndSavesNothing_whenTheOrderBookCarriesNoXPagesHeader() {
        // Anti-Fallback: guessing "1 page" would silently sync a fraction of the region and
        // report success.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withoutPagesHeader();
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("X-Pages");
        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void run_neverExceedsConfiguredConcurrencyCap_andDoesNotCorruptResultsAcrossThreads() {
        int typeIdCount = 40;
        int cap = 4;
        List<Integer> typeIds = new java.util.ArrayList<>();
        for (int i = 1; i <= typeIdCount; i++) {
            typeIds.add(i);
        }
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, typeIds), Set.of(), Set.of(), 15, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(cap));

        runner.run(JITA_HUB);

        // Both bounds matter: >1 proves the work genuinely ran in parallel (a fully sequential
        // runner would also pass a "<= cap" only check), and <= cap proves the configured
        // concurrency cap was actually respected.
        assertThat(fakeClient.peakConcurrentHistoryCalls()).isGreaterThan(1);
        assertThat(fakeClient.peakConcurrentHistoryCalls()).isLessThanOrEqualTo(cap);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(typeIdCount)).save(captor.capture());
        for (ItemSnapshot snapshot : captor.getAllValues()) {
            int typeId = snapshot.getItem().getType_id();
            assertThat(snapshot.getItem().getName()).isEqualTo("Item-" + typeId);
            assertThat(snapshot.getBuyPrice()).isEqualTo((double) typeId);
            assertThat(snapshot.getSellPrice()).isEqualTo(typeId * 2.0);
        }
    }

    @Test
    void run_throwsAndStopsWorkers_whenSyncExceedsConfiguredMaxDuration() {
        int typeIdCount = 20;
        List<Integer> typeIds = new java.util.ArrayList<>();
        for (int i = 1; i <= typeIdCount; i++) {
            typeIds.add(i);
        }
        // 1 worker thread x 20 type_ids x 100ms each = ~2000ms minimum to finish; a 50ms max
        // duration guarantees the sync cannot complete in time, proving the bounded wait in
        // run() actually fires instead of relying on Long.MAX_VALUE (Anti-Unbounded-Loop rule).
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, typeIds), Set.of(), Set.of(), 100, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxSyncDurationMillis(50);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("timed out");
    }

    @Test
    void run_countsExhaustedRateLimitAsFailure_andNeverSavesThatTypeId() {
        // maxConcurrent=1 makes this deterministic: type_id 1 fully completes using healthy
        // headers for its first calls, with only its LAST call (history) reporting the
        // exhausted budget - so the HIGH-3 per-call check doesn't trip type_id 1's own remaining
        // calls (there are none left after history), but IS recorded in time for type_id 2's
        // acquire() to see it and throw EsiRateLimitExhaustedException instead of racing to slip
        // through first. Uses an unknown reset window (resetSeconds=null) deliberately: HIGH-4
        // made a KNOWN reset window pause and then resume instead of failing -
        // exhaustion-as-failure now only applies when no documented recovery time was reported.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setBackoffPauseMillis(10);
        properties.getConcurrency().setMaxBackoffIterations(2);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryRateLimitHeaders(1, new EsiRateLimitHeaders(0, null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 2");

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getItem().getType_id()).isEqualTo(1);
    }

    @Test
    void run_usesTheLastHistoryEntry_whenMultipleHistoryDaysAreReturned() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryOverride(1, List.of(
                new HistoryDetail(10.0, 10.0, 10.0, 1, 2.0, new Date()),
                new HistoryDetail(999.0, 999.0, 999.0, 1, 3.0, new Date())));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        // 999.0 * 3.0, from the LAST entry, not 10.0 * 2.0 from the first.
        assertThat(captor.getValue().getCashFlow()).isEqualTo(2997.0);
    }

    @Test
    void run_setsItemDateToTheSyncRunInstant_notTheLastEsiHistoryDate() {
        // The snapshot's date must represent WHEN THIS SYNC RAN, not the last day the item
        // actually traded on the market (which can be weeks/months stale for rarely-traded items
        // - the root-cause bug this fixes). Uses a deliberately far-past history date to prove
        // the saved date cannot have come from it.
        Date staleHistoryDate = new Date(0L); // 1970-01-01
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryOverride(1, List.of(
                new HistoryDetail(10.0, 10.0, 10.0, 1, 2.0, staleHistoryDate)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        long beforeRun = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long afterRun = System.currentTimeMillis();

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        long savedMillis = captor.getValue().getDate().getTime();
        assertThat(savedMillis).isBetween(beforeRun, afterRun);
    }

    @Test
    void run_usesTheIdenticalDateForEveryItemSavedInTheSameRun() {
        // The whole run represents one "snapshot moment": every ItemSnapshot saved within a
        // single run() must carry the EXACT same date, captured once, rather than a slightly
        // different per-item-call timestamp read from scattered worker threads.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2, 3)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(3)).save(captor.capture());
        List<Date> savedDates = captor.getAllValues().stream().map(ItemSnapshot::getDate).distinct().toList();
        assertThat(savedDates).hasSize(1);
    }

    @Test
    void run_savesZeroCashFlowAndDefaultHistory_whenHistoryIsEmpty() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryOverride(1, List.of());
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getCashFlow()).isEqualTo(0.0);
    }

    @Test
    void run_recordsRateLimitHeaders_fromAFailedCall_notJustSuccessfulOnes() {
        // Critical-1 fix: reproduces the review's live-verified scenario (a 404 whose
        // X-Esi-Error-Limit-Remain still decrements) - type_id 1's history call fails with a 404
        // carrying a low remain/short reset. maxConcurrent=1 makes the ordering deterministic:
        // type_id 2 is only ever attempted AFTER type_id 1 fully completes (including its
        // failure-path header recording), so if those headers were dropped (the pre-fix bug),
        // type_id 2 would sail through with zero wait.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailure(1, new EsiClientException("not found", null, 404,
                new EsiRateLimitHeaders(2, 1), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 2");
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getItem().getType_id()).isEqualTo(2);
    }

    @Test
    void run_treatsStatus420AsStopEverythingUntilReset_notAnOrdinaryPerTypeIdFailure() {
        // Critical-1 fix: a 420 must force the tracked error budget to "exhausted now" even when
        // ESI's own response carries no X-Esi-Error-Limit-Reset header at all, falling back to
        // EsiProperties' configured default reset window - and must still pause the REST of the
        // run (type_id 2), not just log-and-move-on like an ordinary per-type_id failure.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        properties.getConcurrency().setDefaultErrorLimitResetSeconds(1);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailure(1, new EsiClientException("error limited", null, 420, null, null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 2");
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getItem().getType_id()).isEqualTo(2);
    }

    @Test
    void run_checksErrorBudgetBeforeEveryIndividualEsiCall_notJustOncePerTypeId() {
        // HIGH-3 fix: the order-book page response (eve-034 sync speedup: the run's first call)
        // reveals a low remain (below threshold) with a known 1-second reset window - set via the
        // shared `headers` every call returns by default. If the limiter were consulted only once
        // up front, type_id 1's history call would fire immediately with no pause. The fix
        // requires a check before each individual call, so the run must include a forced pause.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(2, 1));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
    }

    @Test
    void run_throttlesMarketOrderCalls_throughADedicatedOrderRateLimiter_separateFromTheErrorBudgetLimiter() {
        // Critical-2 fix: the market-order route (eve-034 sync speedup: now the bulk order-book
        // pages) is paced by its OWN limiter, wholly separate from the error-budget one (which
        // stays wide open here: remain=100 throughout). 3 order-book pages at 1 permit per 200ms
        // window needs >= 2 window rollovers to drain, even though pages 2..3 fetch in parallel.
        EsiProperties properties = properties(3);
        properties.getOrderRateLimit().setLimit(1);
        properties.getOrderRateLimit().setWindowMillis(200);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1), 2, List.of(2), 3, List.of(3)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(350);
    }

    @Test
    void run_recordsRateLimitHeaders_fromTheOrderBookPageFetch_soASubsequentPullIsThrottled() {
        // LOW-6 fix (now applied to the eve-034 order-book page fetch): the page fetch must
        // record its response's headers, not bypass the limiter. The page fetch's headers are deliberately the ONLY low reading here
        // (every type_id-level call reports a healthy remain=100), so a forced pause proves the
        // page-fetch response's headers specifically were recorded, not a per-call effect.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withPageRateLimitHeaders(new EsiRateLimitHeaders(2, 1));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
    }

    @Test
    void run_waitsForInterruptedWorkersToActuallyStop_beforeReturning_afterATimeout() {
        // MEDIUM-5 fix: awaitPullsFinished used to call shutdownNow() then throw immediately,
        // without waiting for interrupted workers to actually stop - letting the single-flight
        // guard flip syncRunning=false while old workers were still mid-request. By the time
        // run() throws, the bounded awaitTermination grace period must already have let the
        // still-sleeping fake call observe its interrupt.
        int typeIdCount = 5;
        List<Integer> typeIds = new java.util.ArrayList<>();
        for (int i = 1; i <= typeIdCount; i++) {
            typeIds.add(i);
        }
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, typeIds), Set.of(), Set.of(), 5000, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        EsiProperties properties = properties(typeIdCount);
        properties.getConcurrency().setMaxSyncDurationMillis(50);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("timed out");

        assertThat(fakeClient.interruptedCallCount()).isGreaterThan(0);
    }

    @Test
    void run_recoversTypeId_whenItsCallFailsWith429OnFirstAttempt_thenSucceedsOnRetry() {
        // eve-020: a single transient 429 on one individual ESI call must no longer permanently
        // abandon that type_id for the whole run - the bounded retry wrapper should recover it.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailuresThenSuccess(1, 1,
                new EsiClientException("too many requests", null, 429, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(2);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getItem().getType_id()).isEqualTo(1);
    }

    @Test
    void run_recoversTypeId_whenItsCallFailsWith520OnFirstAttempt_thenSucceedsOnRetry() {
        // eve-021 FIX B: live production evidence (19000 type_id sync, 1168 failures, 2026-11-21)
        // showed HTTP 520 (Cloudflare "Unknown Error") as the SINGLE LARGEST failure category -
        // 331/1168 (28%) - and it was not retried at all before this fix. 520 is a transient
        // edge/gateway glitch, the same class of problem 429/420 already recover from.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailuresThenSuccess(1, 1,
                new EsiClientException("unknown error", null, 520, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(2);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_recoversTypeId_whenItsCallFailsWith503OnFirstAttempt_thenSucceedsOnRetry() {
        // eve-021 FIX B: 502/503/504 are the same class of transient "upstream temporarily
        // unavailable" gateway error as the confirmed 520 above - broadened alongside it.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailuresThenSuccess(1, 1,
                new EsiClientException("service unavailable", null, 503, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(2);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_doesNotRetry_whenTheFailureIsAnEsiClientExceptionWithStatus400() {
        // eve-021 FIX B regression guard: live evidence showed 400 looked distinct/malformed-
        // request-like, with no indication it is transient - broadening the retryable set to
        // 520/502/503/504 must NOT regress into "retry everything". Proven with maxCallRetries=3
        // (nonzero) to show the configured retry budget is simply never consulted for this status,
        // mirroring the existing 500 non-retry guard below.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(3);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailure(1,
                new EsiClientException("bad request", null, 400, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 1");

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
    }

    @Test
    void run_stopsRetrying_andFailsTypeIdExactlyOnce_whenRetriesAreExhausted() {
        // eve-020: a type_id whose call 429s on EVERY attempt (including every retry) must still
        // fail after exhausting the configured retry count - failureCount must increment exactly
        // ONCE for that type_id, not once per attempt (verified via the "1 failed ... out of 1"
        // message, built directly from failureCount.get()).
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(2);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailure(1,
                new EsiClientException("too many requests", null, 429, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 1");

        // 1 initial attempt + 2 retries = 3 total attempts (maxCallRetries + 1).
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(3);
        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void run_doesNotRetry_whenTheFailureIsAnEsiClientExceptionWithANonRetryableStatus() {
        // eve-020: a 500 (or any status other than 429/420) must fail on the first attempt, with
        // zero retries, exactly as before this fix - proven here with maxCallRetries=3 (nonzero)
        // to show the configured retry budget is simply never consulted for this failure.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(3);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailure(1,
                new EsiClientException("server error", null, 500, new EsiRateLimitHeaders(100, 60), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 1");

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
    }

    @Test
    void run_doesNotRetry_whenTheFailureIsAGenericRuntimeException_notAnEsiClientException() {
        // eve-020: a non-EsiClientException RuntimeException (e.g. a bug in mapping logic, not
        // an ESI HTTP response at all) must never be retried either - proven with maxCallRetries=3
        // (nonzero) to show the retry wrapper's catch clause genuinely never matches this type.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(3);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryGenericFailure(1, new IllegalStateException("not an ESI failure at all"));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 1");

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
    }

    @Test
    void run_recordsRateLimitHeaders_fromARetriedFailedAttempt_notJustTheEventualSuccess() {
        // eve-020: proves a retried-then-successful call's INTERMEDIATE failed attempt's headers
        // get recorded, not just the eventual success's - mirrors the existing Critical-1 test
        // pattern above (run_recordsRateLimitHeaders_fromAFailedCall...): the failed attempt
        // reports a LOW remain (2, below the threshold of 5) with a known 1s reset window; the
        // ratchet rule in EsiRateLimiter means that low reading stays tracked even after the
        // retry's healthy (remain=100) success headers are recorded next, since a higher remain
        // can never replace a lower one within the same reset window. That forces the run's final
        // bookkeeping check (awaitErrorBudget on the next lookup) to have observed the pause -
        // which can only happen if the failed attempt's headers were genuinely recorded, not
        // discarded in favor of only the final success's.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withHistoryFailuresThenSuccess(1, 1,
                new EsiClientException("too many requests", null, 429, new EsiRateLimitHeaders(2, 1), null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_recoversOrderBookPage_whenItFailsWith429OnFirstAttempt_thenSucceedsOnRetry() {
        // eve-020 HIGH-2: the order route (callAndRecordOrderLimit) is the ACTUAL route that
        // failed live - now exercised through the eve-034 bulk order-book page fetch.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withRegionOrdersFailuresThenSuccess(1, 1,
                new EsiClientException("too many requests", null, 429, null,
                        new EsiOrderRateLimitHeaders(null, null, null)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        runner.run(JITA_HUB);

        assertThat(fakeClient.regionOrdersCallCount(1)).isEqualTo(2);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_retryOnOrderBookPage429_waitsForTheRealRetryAfterWindow_notJustTheFlatBackoff() {
        // eve-020 HIGH-1 proof for the order route: the failed attempt's Retry-After=2s header
        // must be recorded into orderRateLimiter BEFORE the retry fires, and the retry's own
        // orderRateLimiter.acquire() (now gated INSIDE the retried supplier, not just before the
        // first attempt) must actually block for that ~2s window - not just the tiny 5ms flat
        // callRetryBackoffMillis floor. Reviewer-confirmed gap: without this gating fix, the
        // retry races ahead of Retry-After and fires ~2s too early.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withRegionOrdersFailuresThenSuccess(1, 1,
                new EsiClientException("too many requests", null, 429, null,
                        new EsiOrderRateLimitHeaders(null, null, 2)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        long start = System.currentTimeMillis();
        runner.run(JITA_HUB);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(1800);
        assertThat(fakeClient.regionOrdersCallCount(1)).isEqualTo(2);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_retryAfter420_waitsForTheErrorBudgetResetWindow_notJustTheFlatBackoff() {
        // eve-020 HIGH-1 proof for the error-budget (420) route: recordErrorLimitFromException
        // forces the tracked remain to 0 for the configured reset window on a 420. With gating
        // moved INSIDE the retried supplier, the RETRY's own rateLimiter.awaitErrorBudget() call
        // must block for that ~1s reset window - not just the tiny 5ms flat callRetryBackoffMillis
        // floor - which is exactly the gap the reviewer flagged (a worker retrying straight into
        // the ban it just observed).
        //
        // Deliberately measures the gap BETWEEN the two getHistory() attempts directly (via
        // fakeClient's recorded per-attempt timestamps), NOT run()'s total elapsed time: the
        // EXISTING (unrelated, already-correct) pre-order-book-page rateLimiter.awaitErrorBudget() call
        // would also force a ~1s wait on its own, so an aggregate elapsed-time assertion would
        // pass even if the retry itself raced ahead ungated - it would prove the wrong thing.
        EsiProperties properties = properties(1);
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxErrorBudgetWaitMillis(5000);
        properties.getConcurrency().setDefaultErrorLimitResetSeconds(1);
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        // No X-Esi-Error-Limit-Reset header on the 420 itself, forcing the fallback to
        // EsiProperties' configured defaultErrorLimitResetSeconds above (also already-covered,
        // unchanged 420 behavior - only the RETRY's own wait is new here).
        fakeClient.withHistoryFailuresThenSuccess(1, 1,
                new EsiClientException("error limited", null, 420, null, null));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);

        runner.run(JITA_HUB);

        List<Long> attemptTimestampsNanos = fakeClient.historyCallTimestampsNanos(1);
        assertThat(attemptTimestampsNanos).hasSize(2);
        long gapMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                attemptTimestampsNanos.get(1) - attemptTimestampsNanos.get(0));
        assertThat(gapMillis).isGreaterThanOrEqualTo(900);
        verify(itemSnapshotRepository, times(1)).save(any());
    }

    @Test
    void run_fetchesAndSavesMissingMaster_thenSavesSnapshot_withoutCountingAFailure() {
        // eve-038: a type_id trading at the hub but missing from the Item master (its seed pull
        // failed earlier) is fetched from ESI's type detail, saved, and synced normally - it no
        // longer fails every sync forever.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withItemDetail(1, "5MN Microwarpdrive I", 46);
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findById(1)).thenReturn(Optional.empty());
        when(itemRepository.save(any(Item.class))).thenAnswer(invocation -> invocation.getArgument(0));
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<Item> itemCaptor = org.mockito.ArgumentCaptor.forClass(Item.class);
        verify(itemRepository, times(1)).save(itemCaptor.capture());
        assertThat(itemCaptor.getValue().getType_id()).isEqualTo(1);
        assertThat(itemCaptor.getValue().getName()).isEqualTo("5MN Microwarpdrive I");
        assertThat(itemCaptor.getValue().getGroup_id()).isEqualTo(46);
        org.mockito.ArgumentCaptor<ItemSnapshot> snapshotCaptor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(snapshotCaptor.capture());
        assertThat(snapshotCaptor.getValue().getItem().getName()).isEqualTo("5MN Microwarpdrive I");
    }

    @Test
    void run_neverCallsTypeDetail_whenTheMasterIsAlreadySeeded() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        assertThat(fakeClient.itemDetailCallCount()).isZero();
        verify(itemRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void run_countsFailure_andSkipsSnapshot_whenMissingMasterCannotBeFetchedFromEsi() {
        // eve-038: the self-heal itself failing (ESI type detail errors) is still a real failure:
        // counted, no snapshot, and no fabricated nameless master.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findById(1)).thenReturn(Optional.empty());
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        assertThatThrownBy(() -> runner.run(JITA_HUB))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("1 failed type_id pull(s) out of 1");

        verify(itemRepository, org.mockito.Mockito.never()).save(any());
        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void run_skipsSnapshotWithoutCountingAsFailure_whenBuyOrdersIsEmpty() {
        // eve-032: an empty buyOrders list must never fall through to
        // ItemProfitCalculator.calculate() (which would fabricate a DEFAULT_PRICE=1.0 buyPrice,
        // producing an absurd percentageProfit) - the type_id is skipped entirely, and skipping
        // is NOT a failure (same philosophy as eve-021's 404-as-no-data carve-out).
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of());
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        // Must NOT throw: a skipped type_id due to an empty order side is not a failure, so
        // run()'s failureCount must stay at 0 for this otherwise-clean single-type_id run.
        runner.run(JITA_HUB);

        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
        // The history call is skipped entirely once buyOrders is known empty (minimal diff:
        // historyResponse is only fetched after both order calls succeed non-empty).
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(0);
    }

    @Test
    void run_savesABuyOnlySnapshot_withoutHistory_whenSellOrdersIsEmpty() {
        // eve-044 (was eve-032's skip): a type_id people only buy still gets a snapshot - its best
        // buy is its quick-sell price on the Appraisal page. No sell, no fabricated 1.0, no
        // profit, and no history call: nothing on that snapshot needs one.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withSellOrdersOverride(1, List.of());
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        ItemSnapshot saved = captor.getValue();
        assertThat(saved.getBuyPrice()).isEqualTo(1.0);
        assertThat(saved.getSellPrice()).isNull();
        assertThat(saved.getPercentageProfit()).isNull();
        assertThat(saved.getCashFlow()).isNull();
        assertThat(saved.getHub()).isEqualTo("jita");
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(0);
    }

    @Test
    void run_savesABuyOnlySnapshot_withASelfHealedMaster_whenTheMasterIsMissing() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(7)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withSellOrdersOverride(7, List.of());
        fakeClient.withItemDetail(7, "Guristas Outlaw Dogtag", 100);
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findById(7)).thenReturn(java.util.Optional.empty());
        when(itemRepository.save(any(com.eve.eve.models.Item.class))).thenAnswer(invocation -> invocation.getArgument(0));
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getItem().getName()).isEqualTo("Guristas Outlaw Dogtag");
        assertThat(captor.getValue().getBuyPrice()).isEqualTo(7.0);
        assertThat(fakeClient.itemDetailCallCount()).isEqualTo(1);
    }

    @Test
    void run_stillSavesSnapshot_whenBothBuyAndSellOrdersAreNonEmpty_regressionForEve032() {
        // Regression guard alongside the eve-032 skip-when-empty behavior above: the ordinary
        // happy path (both sides have real orders) must still save exactly as before - already
        // covered by run_persistsOneItemPerTypeId_acrossConfiguredPageRange, this just pins it
        // with an explicit non-empty override on both sides so the eve-032 check's boundary is
        // unambiguous (neither side is empty, so no skip should occur).
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(5.0, "60003760", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(10.0, "60003760", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getBuyPrice()).isEqualTo(5.0);
        assertThat(captor.getValue().getSellPrice()).isEqualTo(10.0);
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
    }

    @Test
    void run_skipsSnapshotWithoutCountingAsFailure_whenBuyOrdersOnlyAtNonHubStation() {
        // eve-033: buyOrders has real orders, but ALL of them are at a different station than
        // the configured trade hub - so after filtering down to hub-station orders only,
        // buyOrders-at-hub is empty. This must hit the exact same eve-032 skip-not-fail path as
        // a genuinely empty buyOrders list, since a non-hub-station order can never actually be
        // matched against a hub-station sell order anyway.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(
                new com.eve.eve.models.OrderDetail(5.0, "60003999", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(
                new com.eve.eve.models.OrderDetail(10.0, "60003760", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        // Must NOT throw: a skipped type_id due to no hub-station orders on one side is not a
        // failure, matching eve-032's empty-order-list skip semantics.
        runner.run(JITA_HUB);

        verify(itemSnapshotRepository, org.mockito.Mockito.never()).save(any());
        assertThat(fakeClient.historyCallCount(1)).isEqualTo(0);
    }

    @Test
    void run_usesOnlyHubStationPrices_whenCheaperOrMoreExtremeNonHubOrdersAlsoExist() {
        // eve-033 core regression: a cheaper sell / higher buy order exists at a NON-hub station
        // on each side - if the hub-station filter were missing (or a no-op), max(buyOrders)
        // would be 50.0 and min(sellOrders) would be 1.0. The filter must restrict both sides to
        // ONLY the hub-station order (5.0 buy / 20.0 sell) before ItemProfitCalculator ever sees
        // them, proving this changes the COMPUTED price, not just whether a snapshot is saved.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(
                new com.eve.eve.models.OrderDetail(5.0, "60003760", "region", true),
                new com.eve.eve.models.OrderDetail(50.0, "60003999", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(
                new com.eve.eve.models.OrderDetail(20.0, "60003760", "region", false),
                new com.eve.eve.models.OrderDetail(1.0, "60003999", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(JITA_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getBuyPrice()).isEqualTo(5.0);
        assertThat(captor.getValue().getSellPrice()).isEqualTo(20.0);
    }

    // eve-034: a second, non-jita hub used by the 3 tests below - Amarr's real station/region,
    // distinct from JITA_HUB's, so these tests can prove run(hub) actually uses the GIVEN hub's
    // region/station rather than a hardcoded jita one.
    private static final EsiProperties.Hub AMARR_HUB = new EsiProperties.Hub("amarr", "Amarr", 60008494L, 10000043);

    @Test
    void run_usesTheGivenHubsRegionId_notAHardcodedOne_forTheOrderBookFetch() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(5.0, "60008494", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(10.0, "60008494", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(AMARR_HUB);

        assertThat(fakeClient.capturedRegionOrdersRegionIds()).containsExactly(10000043);
    }

    @Test
    void run_usesTheGivenHubsStation_notAHardcodedOne_forFilterToHubStation() {
        // Orders sit at Amarr's station (60008494), not Jita's (60003760). Running with
        // AMARR_HUB must keep them (and save a snapshot); the existing
        // run_usesOnlyHubStationPrices_whenCheaperOrMoreExtremeNonHubOrdersAlsoExist test already
        // proves JITA_HUB would filter these very same orders OUT as non-hub-station.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(5.0, "60008494", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(10.0, "60008494", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(AMARR_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getBuyPrice()).isEqualTo(5.0);
        assertThat(captor.getValue().getSellPrice()).isEqualTo(10.0);
    }

    @Test
    void run_stampsEverySavedSnapshot_withTheGivenHubsSlug() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        fakeClient.withBuyOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(5.0, "60008494", "region", true)));
        fakeClient.withSellOrdersOverride(1, List.of(new com.eve.eve.models.OrderDetail(10.0, "60008494", "region", false)));
        fakeClient.withBuyOrdersOverride(2, List.of(new com.eve.eve.models.OrderDetail(6.0, "60008494", "region", true)));
        fakeClient.withSellOrdersOverride(2, List.of(new com.eve.eve.models.OrderDetail(11.0, "60008494", "region", false)));
        ItemRepository itemRepository = mockItemRepositoryWithMastersForAnyTypeId();
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties(5));

        runner.run(AMARR_HUB);

        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(ItemSnapshot::getHub).containsOnly("amarr");
    }
    @Test
    void run_reusesCachedHistory_onASecondRunBeforeEsiExpires() {
        // eve-039: ESI history changes once a day (Expires = next downtime). A second sync of the
        // same hub before then must take history from the cache - no second history call - while
        // still saving a fresh snapshot for every type_id.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        java.time.Instant now = java.time.Instant.parse("2026-12-17T09:00:00Z");
        fakeClient.withHistoryExpires(now.plus(java.time.Duration.ofHours(2)));
        MarketHistoryCache cache = new MarketHistoryCache(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(fakeClient, new ItemProfitCalculatorImpl(),
                mockItemRepositoryWithMastersForAnyTypeId(), itemSnapshotRepository, properties(5), cache);

        runner.run(JITA_HUB);
        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(1);
        assertThat(fakeClient.historyCallCount(2)).isEqualTo(1);
        org.mockito.ArgumentCaptor<ItemSnapshot> captor = org.mockito.ArgumentCaptor.forClass(ItemSnapshot.class);
        verify(itemSnapshotRepository, times(4)).save(captor.capture());
        // Same history-derived cash flow per type_id on both runs (the fake derives it from type_id).
        assertThat(captor.getAllValues()).extracting(ItemSnapshot::getCashFlow).containsExactlyInAnyOrder(1.0, 2.0, 1.0, 2.0);
    }

    @Test
    void run_fetchesHistoryAgain_onceEsiExpiresHasPassed() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        java.time.Instant now = java.time.Instant.parse("2026-12-17T12:00:00Z");
        fakeClient.withHistoryExpires(java.time.Instant.parse("2026-12-17T11:05:00Z"));
        MarketHistoryCache cache = new MarketHistoryCache(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        MarketItemSyncRunner runner = new MarketItemSyncRunner(fakeClient, new ItemProfitCalculatorImpl(),
                mockItemRepositoryWithMastersForAnyTypeId(), mock(ItemSnapshotRepository.class), properties(5), cache);

        runner.run(JITA_HUB);
        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(2);
    }

    @Test
    void run_neverCachesHistory_whenEsiSentNoExpires() {
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        MarketItemSyncRunner runner = new MarketItemSyncRunner(fakeClient, new ItemProfitCalculatorImpl(),
                mockItemRepositoryWithMastersForAnyTypeId(), mock(ItemSnapshotRepository.class), properties(5));

        runner.run(JITA_HUB);
        runner.run(JITA_HUB);

        assertThat(fakeClient.historyCallCount(1)).isEqualTo(2);
    }
}
