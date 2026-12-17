package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncStatusDto;
import com.eve.eve.repositories.SyncRunRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * eve-037: every sync started through TryStartSync rebuilds the Inter-Hub Trading rows when its
 * pull finishes - also when the pull fails, since a run with a few failed items still saved the
 * rest - and does so before the sync guard is released.
 */
class ManageMarketInformationServiceInterHubHookTest {

    private static final EsiProperties.Hub JITA = new EsiProperties.Hub("jita", "Jita", 60003760L, 10000002);

    private static ManageMarketInformationService service(MarketItemSyncRunner runner, InterHubTradeBuilder builder) {
        EsiProperties properties = new EsiProperties();
        properties.setHubs(List.of(JITA));
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        when(syncRunRepository.save(any(SyncRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return new ManageMarketInformationService(null, null, runner, syncRunRepository, properties, builder);
    }

    private static SyncStatusDto awaitIdle(ManageMarketInformationService service) throws InterruptedException {
        SyncStatusDto status = service.GetSyncStatus();
        for (int attempt = 0; attempt < 250 && status.isRunning(); attempt++) {
            TimeUnit.MILLISECONDS.sleep(20);
            status = service.GetSyncStatus();
        }
        return status;
    }

    @Test
    void rebuildsInterHubRows_afterASuccessfulSync() throws InterruptedException {
        MarketItemSyncRunner runner = mock(MarketItemSyncRunner.class);
        InterHubTradeBuilder builder = mock(InterHubTradeBuilder.class);
        ManageMarketInformationService service = service(runner, builder);

        assertThat(service.TryStartSync("jita", SyncTriggerType.MANUAL)).isTrue();
        SyncStatusDto status = awaitIdle(service);

        assertThat(status.getLastSyncSucceeded()).isTrue();
        InOrder order = inOrder(runner, builder);
        order.verify(runner).run(JITA);
        order.verify(builder).rebuildTodaySafely();
        service.shutdown();
    }

    @Test
    void rebuildsInterHubRows_afterAFailedSync_andStillReportsTheFailure() throws InterruptedException {
        MarketItemSyncRunner runner = mock(MarketItemSyncRunner.class);
        when(runner.run(JITA)).thenThrow(new IllegalStateException("3 type_ids failed"));
        InterHubTradeBuilder builder = mock(InterHubTradeBuilder.class);
        ManageMarketInformationService service = service(runner, builder);

        assertThat(service.TryStartSync("jita", SyncTriggerType.SCHEDULED)).isTrue();
        SyncStatusDto status = awaitIdle(service);

        assertThat(status.isRunning()).isFalse();
        assertThat(status.getLastSyncSucceeded()).isFalse();
        verify(builder, times(1)).rebuildTodaySafely();
        service.shutdown();
    }

    @Test
    void holdsTheSyncGuard_untilTheRebuildIsDone() throws InterruptedException {
        MarketItemSyncRunner runner = mock(MarketItemSyncRunner.class);
        InterHubTradeBuilder builder = mock(InterHubTradeBuilder.class);
        ManageMarketInformationService service = service(runner, builder);
        boolean[] runningDuringRebuild = new boolean[1];
        org.mockito.Mockito.doAnswer(invocation -> {
            runningDuringRebuild[0] = service.GetSyncStatus().isRunning();
            return null;
        }).when(builder).rebuildTodaySafely();

        service.TryStartSync("jita", SyncTriggerType.SCHEDULED);
        awaitIdle(service);

        assertThat(runningDuringRebuild[0]).isTrue();
        service.shutdown();
    }
}
