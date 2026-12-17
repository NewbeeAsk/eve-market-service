package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.repositories.ItemRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

/**
 * Exercises ItemMasterSeeder against a hand-written FakeUniverseEsiMarketClient (Anti-Mock rule:
 * fakes the external ESI HTTP boundary itself; nothing about the orchestration logic under test
 * is faked) - ItemRepository is mocked because it is a thin JPA persistence port (a collaborator,
 * not the logic under test), the same pattern MarketItemSyncRunnerTest already uses.
 */
class ItemMasterSeederTest {

    @Test
    void seedOnStartup_pullsOnlyTheMissingTypeIds_whenItemTableIsPartlySeeded() {
        // eve-038: the old "skip if count() > 0" left type_ids whose first-seed pull failed
        // missing forever. Reconcile: diff the universe list against the table, pull the gap.
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findAllTypeIds()).thenReturn(java.util.List.of(1, 3));
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1, 2), 2, java.util.List.of(3, 4)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup(); // synchronous test-facing entry point

        ArgumentCaptor<Item> captor = ArgumentCaptor.forClass(Item.class);
        verify(itemRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Item::getType_id).containsExactlyInAnyOrder(2, 4);
        assertThat(fakeClient.detailCallCount(1)).isZero();
        assertThat(fakeClient.detailCallCount(3)).isZero();
    }

    @Test
    void seedOnStartup_pullsNoDetails_whenEveryUniverseTypeIdIsAlreadyPresent() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findAllTypeIds()).thenReturn(java.util.List.of(1, 2, 3));
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1, 2, 3)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        verify(itemRepository, never()).save(any());
        assertThat(fakeClient.detailCallCount(1) + fakeClient.detailCallCount(2) + fakeClient.detailCallCount(3)).isZero();
    }

    @Test
    void seedOnStartup_savesOneItemPerTypeId_acrossEveryPageReportedByXPages() {
        // eve-034 sync speedup: the page count comes from ESI's X-Pages (3 here), not from a
        // hardcoded esi.universe.page-end - which had already drifted (54 configured vs 55 live
        // on 2026-12-14), silently dropping a whole page of type_ids from the master table.
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1, 2), 2, java.util.List.of(3), 3, java.util.List.of(4)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        ArgumentCaptor<Item> captor = ArgumentCaptor.forClass(Item.class);
        verify(itemRepository, times(4)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Item::getType_id).containsExactlyInAnyOrder(1, 2, 3, 4);
        assertThat(fakeClient.universePageCalls()).isEqualTo(3);
    }

    @Test
    void seedOnStartup_continuesAndStillSavesOtherTypeIds_whenOneTypeIdDetailCallFailsPermanently() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1, 2, 3)), Set.of(2));
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        verify(itemRepository, times(2)).save(any());
    }

    @Test
    void onApplicationReady_returnsPromptly_dispatchingTheActualSeedToABackgroundThread() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1)), Set.of(), /* perCallDelayMillis */ 2000);
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        long start = System.nanoTime();
        seeder.onApplicationReady(null);
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(500);
    }

    @Test
    void seedOneTypeId_recoversTypeId_whenItsDetailCallFailsOnFirstAttempt_thenSucceedsOnRetry() {
        // Proves the retry-gating path actually works for ItemMasterSeeder specifically (not just
        // by code inspection against MarketItemSyncRunner): EsiCallRetrier + the FakeUniverseEsiMarketClient
        // double's withDetailFailuresThenSuccess were already present but unused by any test
        // before this - mirrors MarketItemSyncRunnerTest's
        // run_recoversTypeId_whenItsCallFailsWith429OnFirstAttempt_thenSucceedsOnRetry.
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        EsiProperties properties = properties();
        properties.getConcurrency().setMaxCallRetries(1);
        properties.getConcurrency().setCallRetryBackoffMillis(5);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1)), Set.of());
        fakeClient.withDetailFailuresThenSuccess(1, 1,
                new EsiClientException("too many requests", null, 429, new EsiRateLimitHeaders(100, 60), null));
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties);

        seeder.seedOnStartup();

        assertThat(fakeClient.detailCallCount(1)).isEqualTo(2);
        ArgumentCaptor<Item> captor = ArgumentCaptor.forClass(Item.class);
        verify(itemRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getType_id()).isEqualTo(1);
    }

    @Test
    void seedOnStartup_savesThePackagedVolume_ofEachNewlySeededTypeId() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(200)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        ArgumentCaptor<Item> captor = ArgumentCaptor.forClass(Item.class);
        verify(itemRepository).save(captor.capture());
        assertThat(captor.getValue().getPackagedVolume()).isEqualTo(2.0);
    }

    @Test
    void seedOnStartup_backfillsPackagedVolume_forPresentRowsThatHaveNone_withoutResavingThem() {
        // eve-043: rows seeded before the column existed have packaged_volume null.
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findAllTypeIds()).thenReturn(java.util.List.of(100, 300));
        when(itemRepository.findTypeIdsWithoutPackagedVolume()).thenReturn(java.util.List.of(300));
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(100, 300)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        verify(itemRepository).updatePackagedVolume(300, 3.0);
        verify(itemRepository, never()).updatePackagedVolume(org.mockito.ArgumentMatchers.eq(100), any());
        verify(itemRepository, never()).save(any());
        assertThat(fakeClient.detailCallCount(100)).isZero();
    }

    @Test
    void seedOnStartup_leavesARowForTheNextStartup_whenItsBackfillCallFails() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findAllTypeIds()).thenReturn(java.util.List.of(1, 2));
        when(itemRepository.findTypeIdsWithoutPackagedVolume()).thenReturn(java.util.List.of(1, 2));
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, java.util.List.of(1, 2)), Set.of(2));
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        verify(itemRepository).updatePackagedVolume(1, 0.01);
        verify(itemRepository, never()).updatePackagedVolume(org.mockito.ArgumentMatchers.eq(2), any());
    }

    @Test
    void hangarVolume_prefersPackagedVolume_thenVolume_thenZero() {
        assertThat(new com.eve.eve.models.ItemDetail("A", 1, 1, 5.0, 2500.0).hangarVolume()).isEqualTo(5.0);
        assertThat(new com.eve.eve.models.ItemDetail("B", 2, 1, null, 0.1).hangarVolume()).isEqualTo(0.1);
        assertThat(new com.eve.eve.models.ItemDetail("C", 3, 1, null, null).hangarVolume()).isEqualTo(0.0);
    }

    @Test
    void onApplicationReady_doesNothing_whenSeedDisabledViaConfig() {
        // Proves the gate lives in onApplicationReady itself, not seedOnStartup: if seedOnStartup
        // had been entered at all, the universe list would have been fetched (it's the very first
        // ESI call seedOnStartup makes) - asserting it never was proves nothing was dispatched.
        ItemRepository itemRepository = mock(ItemRepository.class);
        EsiProperties properties = properties();
        properties.getUniverse().setSeedEnabled(false);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(Map.of(), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties);

        seeder.onApplicationReady(null);

        assertThat(fakeClient.universePageCalls()).isZero();
        org.mockito.Mockito.verifyNoInteractions(itemRepository);
    }

    private EsiProperties properties() {
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setMaxConcurrentTypeIdPulls(5);
        properties.getConcurrency().setErrorLimitRemainThreshold(0);
        properties.getConcurrency().setBackoffPauseMillis(1);
        properties.getConcurrency().setMaxBackoffIterations(1);
        properties.getConcurrency().setMaxCallRetries(0);
        properties.getConcurrency().setMaxSyncDurationMillis(60_000);
        return properties;
    }
}
