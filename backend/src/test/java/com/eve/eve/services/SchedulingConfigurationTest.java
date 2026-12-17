package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncStatusDto;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Mocks ManageMarketInformationService, a collaborator of SchedulingConfiguration (the unit under
 * test), not the guard logic itself - the guard is exercised for real in
 * ManageMarketInformationServiceSyncGuardTest. This proves the cron job shares the single-flight
 * guard with the manual /market/sync endpoint instead of bypassing it via a direct
 * GetItemIdList() call.
 *
 * eve-034 sync speedup: the job now runs ONCE a day and syncs all 5 configured hubs one after
 * another, each as its own guarded run (its own SyncRun row), waiting for the previous sync -
 * including a manual one already in progress - to finish instead of silently skipping a hub.
 */
@org.junit.jupiter.api.Timeout(10) // a scheduler wait bug must fail fast, never hang the build
class SchedulingConfigurationTest {

    private static final long FAST_POLL_MILLIS = 1;

    /**
     * Stateful stand-in for the real single-flight guard: TryStartSync succeeds only when idle,
     * and a running sync finishes after {@code pollsPerSync} further guard interactions (status
     * polls or rejected start attempts - a real sync finishes on its own, whichever call the
     * scheduler happens to be making) - so a scheduler that didn't wait would see rejections.
     */
    private static ManageMarketInformationService guardedService(boolean initiallyRunning, int pollsPerSync,
                                                                 List<String> startedHubs, AtomicInteger rejectedStarts) {
        ManageMarketInformationService service = mock(ManageMarketInformationService.class);
        AtomicBoolean running = new AtomicBoolean(initiallyRunning);
        AtomicInteger pollsLeft = new AtomicInteger(pollsPerSync);
        when(service.TryStartSync(anyString(), eq(SyncTriggerType.SCHEDULED))).thenAnswer(invocation -> {
            if (running.get()) {
                rejectedStarts.incrementAndGet();
                if (pollsLeft.decrementAndGet() <= 0) {
                    running.set(false);
                }
                return false;
            }
            running.set(true);
            pollsLeft.set(pollsPerSync);
            startedHubs.add(invocation.getArgument(0));
            return true;
        });
        when(service.GetSyncStatus()).thenAnswer(invocation -> {
            if (running.get() && pollsLeft.decrementAndGet() <= 0) {
                running.set(false);
            }
            return new SyncStatusDto(running.get(), null, null);
        });
        return service;
    }

    @Test
    void startJob_syncsEveryConfiguredHub_inConfiguredOrder_viaTheGuard_neverGetItemIdListDirectly() {
        List<String> startedHubs = new CopyOnWriteArrayList<>();
        ManageMarketInformationService service = guardedService(false, 3, startedHubs, new AtomicInteger());
        SchedulingConfiguration schedulingConfiguration =
                new SchedulingConfiguration(service, new EsiProperties(), FAST_POLL_MILLIS);

        schedulingConfiguration.startJob();

        assertThat(startedHubs).containsExactly("jita", "amarr", "dodixie", "rens", "hek");
        verify(service, never()).GetItemIdList(any());
    }

    @Test
    void startJob_waitsForAnAlreadyRunningSyncToFinish_insteadOfSkippingTheFirstHub() {
        // A manual sync is already running when the cron fires: the first hub must still be
        // synced once that manual run finishes, not silently dropped for the day.
        List<String> startedHubs = new CopyOnWriteArrayList<>();
        AtomicInteger rejectedStarts = new AtomicInteger();
        ManageMarketInformationService service = guardedService(true, 3, startedHubs, rejectedStarts);
        SchedulingConfiguration schedulingConfiguration =
                new SchedulingConfiguration(service, new EsiProperties(), FAST_POLL_MILLIS);

        schedulingConfiguration.startJob();

        assertThat(rejectedStarts.get()).isGreaterThan(0); // it really did hit the running manual sync
        assertThat(startedHubs).containsExactly("jita", "amarr", "dodixie", "rens", "hek");
    }

    @Test
    void startJob_neverTriesToStartTheNextHubWhileThePreviousHubIsStillSyncing() {
        // With the scheduler waiting for each hub's sync to finish, the guard never has to reject
        // a scheduled start - each TryStartSync call lands on an idle guard.
        List<String> startedHubs = new CopyOnWriteArrayList<>();
        AtomicInteger rejectedStarts = new AtomicInteger();
        ManageMarketInformationService service = guardedService(false, 5, startedHubs, rejectedStarts);
        SchedulingConfiguration schedulingConfiguration =
                new SchedulingConfiguration(service, new EsiProperties(), FAST_POLL_MILLIS);

        schedulingConfiguration.startJob();

        assertThat(rejectedStarts.get()).isZero();
        assertThat(startedHubs).hasSize(5);
    }

    /**
     * eve-040: four times a day, at 00:00, 06:00, 12:00 and 18:00 UTC (EVE time). Read via
     * reflection, and the real next fire times computed by Spring's own cron parser, rather than
     * relying on the scheduler to actually fire.
     */
    @Test
    void startJob_isScheduledFourTimesADay_at00_06_12_18Utc() throws NoSuchMethodException {
        Method startJob = SchedulingConfiguration.class.getMethod("startJob");

        Scheduled scheduled = startJob.getAnnotation(Scheduled.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.zone()).isEqualTo("UTC");
        org.springframework.scheduling.support.CronExpression cron =
                org.springframework.scheduling.support.CronExpression.parse(scheduled.cron());
        java.time.ZonedDateTime t = java.time.ZonedDateTime.parse("2026-12-17T09:57:00Z");
        java.util.List<String> fires = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            t = cron.next(t);
            fires.add(t.toString());
        }
        assertThat(fires).containsExactly("2026-12-17T12:00Z", "2026-12-17T18:00Z",
                "2026-12-18T00:00Z", "2026-12-18T06:00Z", "2026-12-18T12:00Z");
    }
}
