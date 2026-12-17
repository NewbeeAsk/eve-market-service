package com.eve.eve.services;

import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncRunDto;
import com.eve.eve.models.dto.SyncRunsPageDto;
import com.eve.eve.repositories.SyncRunRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Proves ManageMarketInformationService persists one SyncRun row per guarded sync attempt
 * (started/completed/succeeded/triggerType) and exposes it via GetSyncHistory(), alongside the
 * existing single-flight guard semantics (ManageMarketInformationServiceSyncGuardTest) which this
 * class leaves untouched. SyncRunRepository is a Mockito mock here (not the class under test;
 * the real Postgres-backed behavior is proven separately in SyncRunRepositoryTest and the full
 * round-trip integration test), matching this project's existing pattern of mocking the
 * ItemRepository infra collaborator in MarketItemSyncRunnerTest.
 */
class ManageMarketInformationServiceSyncHistoryTest {

    private static SyncRunRepository savingMock() {
        SyncRunRepository repo = mock(SyncRunRepository.class);
        when(repo.save(any(SyncRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return repo;
    }

    @Test
    void tryStartSync_persistsSyncRun_withManualTriggerAndSucceededTrue_whenWorkCompletes()
            throws InterruptedException {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);
        Instant before = Instant.now();

        service.tryStartSync(workDone::countDown, SyncTriggerType.MANUAL, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        ArgumentCaptor<SyncRun> captor = ArgumentCaptor.forClass(SyncRun.class);
        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                break;
            }
            Thread.sleep(50);
        }
        verify(syncRunRepository, times(2)).save(captor.capture());
        SyncRun completedRun = captor.getAllValues().get(1);

        assertThat(completedRun.getStartedAt()).isAfterOrEqualTo(before);
        assertThat(completedRun.getTriggerType()).isEqualTo(SyncTriggerType.MANUAL);
        assertThat(completedRun.getCompletedAt()).isNotNull();
        assertThat(completedRun.getSucceeded()).isTrue();
    }

    @Test
    void tryStartSync_persistsSucceededFalse_whenWorkThrows() throws InterruptedException {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);

        service.tryStartSync(() -> {
            workDone.countDown();
            throw new RuntimeException("simulated ESI failure");
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        ArgumentCaptor<SyncRun> captor = ArgumentCaptor.forClass(SyncRun.class);
        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                break;
            }
            Thread.sleep(50);
        }
        verify(syncRunRepository, times(2)).save(captor.capture());
        SyncRun completedRun = captor.getAllValues().get(1);

        assertThat(completedRun.getSucceeded()).isFalse();
        assertThat(completedRun.getCompletedAt()).isNotNull();
    }

    @Test
    void tryStartSync_persistsScheduledTriggerType_whenCalledWithScheduled() throws InterruptedException {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);

        service.tryStartSync(workDone::countDown, SyncTriggerType.SCHEDULED, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        ArgumentCaptor<SyncRun> captor = ArgumentCaptor.forClass(SyncRun.class);
        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                break;
            }
            Thread.sleep(50);
        }
        verify(syncRunRepository, times(2)).save(captor.capture());

        assertThat(captor.getValue().getTriggerType()).isEqualTo(SyncTriggerType.SCHEDULED);
    }

    @Test
    void tryStartSync_doesNotPersistSecondRow_whenSyncAlreadyRunning() throws InterruptedException {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch firstWorkStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstWork = new CountDownLatch(1);

        service.tryStartSync(() -> {
            firstWorkStarted.countDown();
            try {
                releaseFirstWork.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }, SyncTriggerType.MANUAL, "jita");
        assertThat(firstWorkStarted.await(2, TimeUnit.SECONDS)).isTrue();

        boolean secondStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");

        assertThat(secondStarted).isFalse();
        verify(syncRunRepository, times(1)).save(any(SyncRun.class));
        releaseFirstWork.countDown();
    }

    @Test
    void getSyncHistory_mapsSyncRunToDto_includingComputedDurationMillis() {
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        Instant startedAt = Instant.parse("2026-01-01T00:00:00Z");
        Instant completedAt = Instant.parse("2026-01-01T00:00:05Z");
        SyncRun run = new SyncRun(startedAt, SyncTriggerType.MANUAL, "jita");
        run.complete(true, completedAt);
        Page<SyncRun> page = new PageImpl<>(List.of(run), PageRequest.of(0, 20), 1);
        when(syncRunRepository.findAllByOrderByStartedAtDesc(eq(PageRequest.of(0, 20)))).thenReturn(page);
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);

        SyncRunsPageDto result = service.GetSyncHistory(0, 20);

        assertThat(result.getContent()).hasSize(1);
        SyncRunDto dto = result.getContent().get(0);
        assertThat(dto.getStartedAt()).isEqualTo(startedAt.toString());
        assertThat(dto.getCompletedAt()).isEqualTo(completedAt.toString());
        assertThat(dto.getDurationMillis()).isEqualTo(5000L);
        assertThat(dto.getSucceeded()).isTrue();
        assertThat(dto.getTriggerType()).isEqualTo("MANUAL");
        assertThat(result.getPage()).isEqualTo(0);
        assertThat(result.getSize()).isEqualTo(20);
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test
    void getSyncHistory_leavesDurationMillisNull_whenCompletedAtIsNull() {
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        SyncRun stillRunning = new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        Page<SyncRun> page = new PageImpl<>(List.of(stillRunning), PageRequest.of(0, 20), 1);
        when(syncRunRepository.findAllByOrderByStartedAtDesc(any())).thenReturn(page);
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);

        SyncRunsPageDto result = service.GetSyncHistory(0, 20);

        SyncRunDto dto = result.getContent().get(0);
        assertThat(dto.getCompletedAt()).isNull();
        assertThat(dto.getDurationMillis()).isNull();
        assertThat(dto.getSucceeded()).isNull();
    }

    @Test
    void getSyncStatus_isUnaffectedByHistoryPersistence_afterSuccessfulSync() throws InterruptedException {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);

        service.tryStartSync(workDone::countDown, SyncTriggerType.MANUAL, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        AtomicReference<Boolean> runningEventually = new AtomicReference<>(true);
        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                runningEventually.set(false);
                break;
            }
            Thread.sleep(50);
        }

        assertThat(runningEventually.get()).isFalse();
        assertThat(service.GetSyncStatus().getLastSyncSucceeded()).isTrue();
        assertThat(service.GetSyncStatus().getLastCompletedAt()).isNotNull();
    }

    @Test
    void tryStartSync_marksRowFailed_whenExecutorRejectsSubmission() {
        SyncRunRepository syncRunRepository = savingMock();
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        service.shutdown();

        assertThatThrownBy(() -> service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita"))
                .isInstanceOf(RejectedExecutionException.class);

        ArgumentCaptor<SyncRun> captor = ArgumentCaptor.forClass(SyncRun.class);
        verify(syncRunRepository, times(2)).save(captor.capture());
        SyncRun rejectedRun = captor.getAllValues().get(1);
        assertThat(rejectedRun.getSucceeded()).isFalse();
        assertThat(rejectedRun.getCompletedAt()).isNotNull();
    }

    /**
     * Regression test for the bug where the initial SyncRun history save (right after the CAS
     * sets syncRunning=true, before syncExecutor.execute(...)) ran outside any guard-releasing
     * try/catch: if it threw, syncRunning stayed stuck at true forever and the exception
     * propagated uncaught, meaning every future POST /market/sync and GET /market/items call
     * would 409 "already_running" forever after a single transient DB write failure. History-
     * write failures must never block the guard OR the actual sync from running.
     */
    @Test
    void tryStartSync_releasesGuardAndStillRunsWork_whenInitialHistorySaveFails()
            throws InterruptedException {
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        when(syncRunRepository.save(any(SyncRun.class)))
                .thenThrow(new RuntimeException("simulated DB failure on initial save"));
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);

        boolean started = service.tryStartSync(workDone::countDown, SyncTriggerType.MANUAL, "jita");

        assertThat(started).isTrue();
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();
        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(service.GetSyncStatus().isRunning()).isFalse();

        boolean secondStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
        assertThat(secondStarted).isTrue();
    }

    /**
     * Regression test for the bug where the completion SyncRun history save (inside the
     * executor lambda's finally block) ran BEFORE syncRunning.set(false) in that same finally
     * block: if the save threw, the finally block aborted partway through and
     * syncRunning.set(false) - its last statement - never executed, leaving the guard stuck.
     */
    @Test
    void tryStartSync_releasesGuard_whenCompletionHistorySaveFails() throws InterruptedException {
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        when(syncRunRepository.save(any(SyncRun.class)))
                .thenAnswer(invocation -> invocation.getArgument(0))
                .thenThrow(new RuntimeException("simulated DB failure on completion save"));
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        CountDownLatch workDone = new CountDownLatch(1);

        service.tryStartSync(workDone::countDown, SyncTriggerType.MANUAL, "jita");
        assertThat(workDone.await(2, TimeUnit.SECONDS)).isTrue();

        for (int attempt = 0; attempt < 20; attempt++) {
            if (!service.GetSyncStatus().isRunning()) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(service.GetSyncStatus().isRunning()).isFalse();

        boolean secondStarted = service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita");
        assertThat(secondStarted).isTrue();
    }

    /**
     * Regression test for the bug where the rejection-branch SyncRun history save ran BEFORE
     * syncRunning.set(false) in that branch's own flow: if that save threw, its RuntimeException
     * would propagate instead of the original RejectedExecutionException, AND syncRunning.set(
     * false) - after it - would never execute, leaving the guard stuck. The original
     * RejectedExecutionException must still propagate, and the guard must still release.
     */
    @Test
    void tryStartSync_resetsGuardAndRethrowsOriginalException_whenRejectionHistorySaveFails() {
        SyncRunRepository syncRunRepository = mock(SyncRunRepository.class);
        when(syncRunRepository.save(any(SyncRun.class)))
                .thenAnswer(invocation -> invocation.getArgument(0))
                .thenThrow(new RuntimeException("simulated DB failure on rejection save"));
        ManageMarketInformationService service =
                new ManageMarketInformationService(null, null, null, syncRunRepository, null);
        service.shutdown();

        assertThatThrownBy(() -> service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita"))
                .isInstanceOf(RejectedExecutionException.class);
        assertThat(service.GetSyncStatus().isRunning()).isFalse();

        // Guard must not be stuck: a second attempt must also be allowed to start (it too hits
        // the same shut-down executor and is rejected again - proving the guard reset rather
        // than proving a successful sync, since the executor itself stays dead for this test).
        assertThatThrownBy(() -> service.tryStartSync(() -> { }, SyncTriggerType.MANUAL, "jita"))
                .isInstanceOf(RejectedExecutionException.class);
        assertThat(service.GetSyncStatus().isRunning()).isFalse();
    }
}
