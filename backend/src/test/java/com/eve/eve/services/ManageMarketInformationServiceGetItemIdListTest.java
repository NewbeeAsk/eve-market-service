package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncStatusDto;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import com.eve.eve.repositories.SyncRunRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Proves ManageMarketInformationService.GetItemIdList() correctly delegates to
 * MarketItemSyncRunner.run() (unit-level delegation + failure accounting is covered exhaustively
 * in MarketItemSyncRunnerTest) and that a failing sync run still flows through the single-flight
 * guard correctly, fixing the "a failed sync still reports lastSyncSucceeded=true" gap (eve-011):
 * tryStartSync's catch(RuntimeException) must see the failure MarketItemSyncRunner throws.
 */
class ManageMarketInformationServiceGetItemIdListTest {

    @Test
    void tryStartSync_reportsSyncFailed_whenATypeIdPullFails() throws InterruptedException {
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setMaxConcurrentTypeIdPulls(5);
        properties.getConcurrency().setErrorLimitRemainThreshold(0);
        properties.getConcurrency().setBackoffPauseMillis(1);
        properties.getConcurrency().setMaxBackoffIterations(1);
        // eve-034: service.GetItemIdList(hub) (called below via an explicit lambda) needs the
        // "jita" hub resolved against this same properties object - station 60003760 matches
        // FakeEsiMarketClient's hardcoded OrderDetail location_id literal.
        EsiProperties.Hub jitaHub = new EsiProperties.Hub("jita", "Jita", 60003760L, 10000002);
        properties.setHubs(List.of(jitaHub));

        // Set.of(2) (an ESI failure trigger) is replaced by a missing-master trigger: nothing
        // calls getItemDetail() for type_id 2 anymore, so the failure must come from the master
        // lookup instead - findById(1) returns a seeded master, findById(2) returns empty.
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(1, 2)),
                Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.findById(1)).thenReturn(Optional.of(new Item(1, "Item-1", 1)));
        when(itemRepository.findById(2)).thenReturn(Optional.empty());
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties);
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        when(syncRunRepository.save(any(SyncRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, mock(ItemSnapshotRepository.class), runner, syncRunRepository, properties);

        boolean started = service.tryStartSync(() -> service.GetItemIdList(jitaHub), SyncTriggerType.MANUAL, "jita");
        assertThat(started).isTrue();

        SyncStatusDto status = null;
        for (int attempt = 0; attempt < 250 && (status == null || status.isRunning()); attempt++) {
            status = service.GetSyncStatus();
            if (status.isRunning()) {
                TimeUnit.MILLISECONDS.sleep(20);
            }
        }

        assertThat(status.isRunning()).isFalse();
        assertThat(status.getLastSyncSucceeded()).isFalse();
        service.shutdown();
    }

    @Test
    void tryStartSync_throwsUnknownHubException_synchronously_withoutStartingASync_whenHubIsUnknown() {
        EsiProperties properties = new EsiProperties();
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, properties);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.TryStartSync("notarealhub", SyncTriggerType.MANUAL))
                .isInstanceOf(UnknownHubException.class)
                .hasMessageContaining("notarealhub");

        assertThat(service.GetSyncStatus().isRunning()).isFalse();
        org.mockito.Mockito.verifyNoInteractions(syncRunRepository);
    }

    @Test
    void getHubs_mapsEveryConfiguredHubToASlugAndDisplayNameOnlyDto_inConfiguredOrder() {
        EsiProperties properties = new EsiProperties();
        properties.setHubs(List.of(
                new EsiProperties.Hub("jita", "Jita", 60003760L, 10000002),
                new EsiProperties.Hub("amarr", "Amarr", 60008494L, 10000043)));
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, null, properties);

        List<com.eve.eve.models.dto.HubDto> result = service.GetHubs();

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getSlug()).isEqualTo("jita");
        assertThat(result.get(0).getDisplayName()).isEqualTo("Jita");
        assertThat(result.get(1).getSlug()).isEqualTo("amarr");
        assertThat(result.get(1).getDisplayName()).isEqualTo("Amarr");
    }
}
