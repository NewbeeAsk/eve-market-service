package com.eve.eve.services;

import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncStatusDto;
import com.eve.eve.repositories.SyncRunRepository;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exercises the single-flight sync guard in {@link ManageMarketInformationService} directly,
 * using the package-private {@code tryStartSync(Runnable)} seam so tests can supply a lightweight
 * stand-in for the real (network-bound) {@code GetItemIdList()} work instead of making real ESI
 * calls. No mocking framework is used on the class under test (Anti-Mock rule): this is the real
 * service, exercising its real AtomicBoolean guard.
 *
 * RegionRepository/ItemRepository/MarketItemSyncRunner are passed as null: this test path never
 * calls GetRegionsList() or GetItemIdList() for real, so those collaborators are never
 * dereferenced.
 */
class ManageMarketInformationServiceSyncGuardTest {

    /**
     * This test class exercises only the guard (CAS + executor + volatile-status) behavior, not
     * SyncRun history persistence (covered in ManageMarketInformationServiceSyncHistoryTest), so
     * SyncRunRepository is a Mockito mock satisfying the now-mandatory save() calls rather than a
     * real repository.
     */
    private static SyncRunRepository syncRunRepository() {
        SyncRunRepository repo = mock(SyncRunRepository.class);
        when(repo.save(any(SyncRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return repo;
    }

    @Test
    void tryStartSync_returnsTrueAndRunsWork_whenNoSyncIsRunning() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch workRanLatch = new CountDownLatch(1);

        boolean started = service.tryStartSync(workRanLatch::countDown, SyncTriggerType.MANUAL, "jita");

        assertThat(started).isTrue();
        assertThat(workRanLatch.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void tryStartSync_returnsFalse_whenSyncAlreadyRunning() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch firstWorkStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstWork = new CountDownLatch(1);

        boolean firstStarted = service.tryStartSync(() -> {
            firstWorkStarted.countDown();
            try {
                releaseFirstWork.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(firstWorkStarted.await(2, TimeUnit.SECONDS)).isTrue();

        boolean secondStarted = service.tryStartSync(
                () -> fail("second work must never run while first sync is in flight"), SyncTriggerType.MANUAL, "jita");

        assertThat(firstStarted).isTrue();
        assertThat(secondStarted).isFalse();
        releaseFirstWork.countDown();
    }

    /**
     * Explicit cross-trigger-type regression test: the single AtomicBoolean guard is shared
     * across MANUAL and SCHEDULED triggers (now operationally much more relevant with syncs
     * running 4x/day instead of once). Proves a SCHEDULED sync in progress blocks a subsequent
     * MANUAL attempt, and vice versa - not just same-trigger-type blocking, already covered by
     * tryStartSync_returnsFalse_whenSyncAlreadyRunning above.
     */
    @Test
    void tryStartSync_blocksAcrossTriggerTypes_scheduledInProgressBlocksManualAndViceVersa() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch scheduledStarted = new CountDownLatch(1);
        CountDownLatch releaseScheduled = new CountDownLatch(1);

        boolean scheduledStartedFlag = service.tryStartSync(() -> {
            scheduledStarted.countDown();
            try {
                releaseScheduled.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }, SyncTriggerType.SCHEDULED, "jita");
        assertThat(scheduledStarted.await(2, TimeUnit.SECONDS)).isTrue();

        boolean manualBlocked = service.tryStartSync(
                () -> fail("manual work must never run while a scheduled sync is in flight"), SyncTriggerType.MANUAL, "jita");

        assertThat(scheduledStartedFlag).isTrue();
        assertThat(manualBlocked).isFalse();
        releaseScheduled.countDown();

        // Wait for the first (scheduled) run to fully release the guard before proving the
        // reverse direction, so the second tryStartSync below isn't blocked by run #1's leftovers.
        boolean manualStarted = false;
        for (int attempt = 0; attempt < 20 && !manualStarted; attempt++) {
            manualStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
            if (!manualStarted) {
                Thread.sleep(50);
            }
        }
        assertThat(manualStarted).isTrue();

        CountDownLatch secondManualStarted = new CountDownLatch(1);
        CountDownLatch releaseSecondManual = new CountDownLatch(1);
        boolean secondManualStartedFlag = false;
        for (int attempt = 0; attempt < 20 && !secondManualStartedFlag; attempt++) {
            secondManualStartedFlag = service.tryStartSync(() -> {
                secondManualStarted.countDown();
                try {
                    releaseSecondManual.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }, SyncTriggerType.MANUAL, "jita");
            if (!secondManualStartedFlag) {
                Thread.sleep(50);
            }
        }
        assertThat(secondManualStartedFlag).isTrue();
        assertThat(secondManualStarted.await(2, TimeUnit.SECONDS)).isTrue();

        boolean scheduledBlocked = service.tryStartSync(
                () -> fail("scheduled work must never run while a manual sync is in flight"), SyncTriggerType.SCHEDULED, "jita");

        assertThat(scheduledBlocked).isFalse();
        releaseSecondManual.countDown();
    }

    @Test
    void tryStartSync_runsWorkOnNamedThread() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> threadName = new AtomicReference<>();

        service.tryStartSync(() -> {
            threadName.set(Thread.currentThread().getName());
            latch.countDown();
        }, SyncTriggerType.MANUAL, "jita");

        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(threadName.get()).isEqualTo("market-sync");
    }

    /**
     * Regression test: the single-thread executor was never shut down (leak at application
     * shutdown, no @PreDestroy), and a RejectedExecutionException from syncExecutor.execute(...)
     * would leave syncRunning stuck at true forever (the CAS had already set it, with no
     * finally to reset it). shutdown() is the @PreDestroy hook; calling it and then attempting
     * another sync must both (a) surface the rejection to the caller and (b) leave the guard
     * reset (running=false), not stuck.
     */
    @Test
    void shutdown_stopsExecutor_andResetsGuard_soSubsequentSyncCannotStartButIsNotStuckRunning() {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);

        service.shutdown();

        assertThatThrownBy(() -> service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita"))
                .isInstanceOf(RejectedExecutionException.class);

        SyncStatusDto status = service.GetSyncStatus();
        assertThat(status.isRunning()).isFalse();
    }

    @Test
    void tryStartSync_releasesGuard_afterWorkCompletes_allowingNewSyncToStart() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch firstWorkDone = new CountDownLatch(1);
        service.tryStartSync(firstWorkDone::countDown, SyncTriggerType.MANUAL, "jita");
        assertThat(firstWorkDone.await(2, TimeUnit.SECONDS)).isTrue();

        // Guard release happens in a finally block right after work.run() returns, but on a
        // different thread than this assertion, so poll briefly instead of asserting instantly.
        boolean secondStarted = false;
        for (int attempt = 0; attempt < 20 && !secondStarted; attempt++) {
            secondStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
            if (!secondStarted) {
                Thread.sleep(50);
            }
        }

        assertThat(secondStarted).isTrue();
    }

    @Test
    void tryStartSync_releasesGuard_whenWorkThrowsException() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch failingWorkDone = new CountDownLatch(1);
        service.tryStartSync(() -> {
            failingWorkDone.countDown();
            throw new RuntimeException("simulated ESI failure");
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(failingWorkDone.await(2, TimeUnit.SECONDS)).isTrue();

        boolean secondStarted = false;
        for (int attempt = 0; attempt < 20 && !secondStarted; attempt++) {
            secondStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
            if (!secondStarted) {
                Thread.sleep(50);
            }
        }

        assertThat(secondStarted).isTrue();
    }

    @Test
    void getSyncStatus_reportsNotRunningAndNullLastCompletedAt_beforeAnySyncRuns() {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);

        SyncStatusDto status = service.GetSyncStatus();

        assertThat(status.isRunning()).isFalse();
        assertThat(status.getLastCompletedAt()).isNull();
    }

    @Test
    void getSyncStatus_reportsRunningTrue_whileSyncInProgress() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch workStarted = new CountDownLatch(1);
        CountDownLatch releaseWork = new CountDownLatch(1);
        service.tryStartSync(() -> {
            workStarted.countDown();
            try {
                releaseWork.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(workStarted.await(2, TimeUnit.SECONDS)).isTrue();

        SyncStatusDto status = service.GetSyncStatus();

        assertThat(status.isRunning()).isTrue();
        assertThat(status.getLastCompletedAt()).isNull();
        releaseWork.countDown();
    }

    @Test
    void getSyncStatus_reportsRunningFalseAndLastCompletedAt_afterSyncCompletes() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch workDone = new CountDownLatch(1);
        service.tryStartSync(workDone::countDown, SyncTriggerType.MANUAL, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        SyncStatusDto status = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            status = service.GetSyncStatus();
            if (!status.isRunning() && status.getLastCompletedAt() != null) {
                break;
            }
            Thread.sleep(50);
        }

        assertThat(status.isRunning()).isFalse();
        assertThat(status.getLastCompletedAt()).isNotNull();
        assertThat(status.getLastSyncSucceeded()).isTrue();
    }

    /**
     * Regression test for the finally-block-only completion tracking bug: the completion path
     * used to set lastSyncCompletedAt unconditionally regardless of whether work threw, so a
     * failed sync was reported identically to a successful one. The guarded work's exception
     * must be caught (and logged, not lost to a raw stderr stack trace) and the outcome recorded
     * so GetSyncStatus() can distinguish failure from success.
     */
    @Test
    void getSyncStatus_reportsFailure_whenGuardedWorkThrows() throws InterruptedException {
        ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
        CountDownLatch failingWorkDone = new CountDownLatch(1);
        service.tryStartSync(() -> {
            failingWorkDone.countDown();
            throw new RuntimeException("simulated ESI failure");
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(failingWorkDone.await(2, TimeUnit.SECONDS)).isTrue();

        SyncStatusDto status = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            status = service.GetSyncStatus();
            if (!status.isRunning() && status.getLastCompletedAt() != null) {
                break;
            }
            Thread.sleep(50);
        }

        assertThat(status.isRunning()).isFalse();
        assertThat(status.getLastCompletedAt()).isNotNull();
        assertThat(status.getLastSyncSucceeded()).isFalse();
    }

    /**
     * Regression test for the status read-order race: the writer (tryStartSync's completion
     * path) sets lastSyncCompletedAt, then syncRunning=false, in that order. If GetSyncStatus()
     * read those two fields in the opposite order, a concurrent poller could observe
     * running=false paired with a stale-or-null lastCompletedAt from before the just-finished
     * run.
     *
     * Deliberately checks only for the null-paired-with-not-running manifestation, never by
     * comparing two non-null Instant.now() strings against each other: under the heavy
     * concurrent load this test generates, distinct Instant.now() calls can render to the
     * identical string at common clock resolutions, so "is this timestamp stale" can't be
     * decided by string comparison without risking false positives unrelated to the real bug.
     * null vs non-null has no such ambiguity. lastSyncCompletedAt only transitions null ->
     * non-null once (on the very first sync) and never reverts, so a concurrent poller hammering
     * GetSyncStatus() across many rapid real sync cycles gets its one genuine opportunity to
     * land in the race window right at that first transition; running many cycles keeps the
     * system under realistic contention for the whole test rather than relying on a single
     * isolated handoff. The whole procedure is repeated across several independent passes (each
     * with its own fresh service, so each gets its own null -> non-null transition to race
     * against) to multiply the number of independent chances the race gets to land.
     *
     * The "has a sync started yet" gate is tracked purely from the poller thread's OWN prior
     * GetSyncStatus() observations (everSeenRunning), never from a separate flag written by the
     * main thread: a separate cross-thread flag, read at a different instant than the status
     * snapshot it's meant to gate, reintroduces exactly the same class of torn-read false
     * positive this test exists to rule out in the production code - just in the test harness
     * instead.
     */
    @Test
    void getSyncStatus_neverReportsNotRunningWithNullTimestamp_onceASyncHasStarted_underConcurrentPolling()
            throws InterruptedException {
        int passes = 200;
        int cyclesPerPass = 300;
        int totalViolations = 0;

        for (int pass = 0; pass < passes; pass++) {
            ManageMarketInformationService service = new ManageMarketInformationService(null, null, null, syncRunRepository(), null);
            AtomicBoolean stop = new AtomicBoolean(false);
            AtomicInteger violationCount = new AtomicInteger(0);

            Thread poller = new Thread(() -> {
                boolean everSeenRunning = false;
                while (!stop.get()) {
                    SyncStatusDto status = service.GetSyncStatus();
                    if (status.isRunning()) {
                        everSeenRunning = true;
                    } else if (everSeenRunning && status.getLastCompletedAt() == null) {
                        violationCount.incrementAndGet();
                    }
                }
            });
            poller.start();

            for (int i = 0; i < cyclesPerPass; i++) {
                boolean started = false;
                while (!started) {
                    started = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
                }
            }

            SyncStatusDto finalStatus = service.GetSyncStatus();
            for (int attempt = 0; attempt < 200 && finalStatus.isRunning(); attempt++) {
                Thread.sleep(5);
                finalStatus = service.GetSyncStatus();
            }
            stop.set(true);
            poller.join(2000);

            totalViolations += violationCount.get();
        }

        assertThat(totalViolations).isZero();
    }
}
