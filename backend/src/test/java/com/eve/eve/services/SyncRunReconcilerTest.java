package com.eve.eve.services;

import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.repositories.SyncRunRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises SyncRunReconciler.reconcileOrphanedSyncRuns() against the real eve_db_test Postgres
 * database (Anti-Mock rule: no DB mocking) - same @DataJpaTest/Replace.NONE pattern as
 * SyncRunRepositoryTest, since SyncRunReconciler's only collaborator is the real SyncRunRepository
 * bean this test context already provides. Proves the fix for the live defect where a sync_run
 * row is left with completed_at=NULL forever if the backend process dies mid-sync: on the next
 * startup, any such orphaned row must be reconciled (succeeded=false, completedAt set), while
 * rows that already completed normally must be left untouched.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SyncRunReconcilerTest {

    @Autowired
    private SyncRunRepository syncRunRepository;

    @BeforeEach
    void clearSyncRuns() {
        syncRunRepository.deleteAll();
    }

    @AfterEach
    void cleanupSyncRuns() {
        syncRunRepository.deleteAll();
    }

    @Test
    void reconcileOrphanedSyncRuns_marksOrphanedRowsFailed_andLeavesAlreadyCompletedRowUnchanged() {
        SyncRun orphan1 = syncRunRepository.save(
                new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita"));
        SyncRun orphan2 = syncRunRepository.save(
                new SyncRun(Instant.parse("2026-01-02T00:00:00Z"), SyncTriggerType.SCHEDULED, "jita"));
        SyncRun completed = new SyncRun(Instant.parse("2026-01-03T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        Instant originalCompletedAt = Instant.parse("2026-01-03T00:05:00Z");
        completed.complete(true, originalCompletedAt);
        completed = syncRunRepository.save(completed);

        new SyncRunReconciler(syncRunRepository).reconcileOrphanedSyncRuns();

        SyncRun reconciledOrphan1 = syncRunRepository.findById(orphan1.getId()).orElseThrow();
        SyncRun reconciledOrphan2 = syncRunRepository.findById(orphan2.getId()).orElseThrow();
        SyncRun unchangedCompleted = syncRunRepository.findById(completed.getId()).orElseThrow();

        assertThat(reconciledOrphan1.getSucceeded()).isFalse();
        assertThat(reconciledOrphan1.getCompletedAt()).isNotNull();
        assertThat(reconciledOrphan2.getSucceeded()).isFalse();
        assertThat(reconciledOrphan2.getCompletedAt()).isNotNull();
        assertThat(unchangedCompleted.getSucceeded()).isTrue();
        assertThat(unchangedCompleted.getCompletedAt()).isEqualTo(originalCompletedAt);
    }

    @Test
    void reconcileOrphanedSyncRuns_leavesRowStartedAfterBootInstantUntouched_butReconcilesRowStartedBeforeIt() {
        SyncRun orphanBeforeBoot = syncRunRepository.save(
                new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita"));

        SyncRunReconciler reconciler = new SyncRunReconciler(syncRunRepository);

        SyncRun rowStartedAfterBoot = syncRunRepository.save(
                new SyncRun(Instant.now(), SyncTriggerType.MANUAL, "jita"));

        reconciler.reconcileOrphanedSyncRuns();

        SyncRun reconciledBeforeBoot = syncRunRepository.findById(orphanBeforeBoot.getId()).orElseThrow();
        SyncRun untouchedAfterBoot = syncRunRepository.findById(rowStartedAfterBoot.getId()).orElseThrow();

        assertThat(reconciledBeforeBoot.getSucceeded()).isFalse();
        assertThat(reconciledBeforeBoot.getCompletedAt()).isNotNull();
        assertThat(untouchedAfterBoot.getSucceeded()).isNull();
        assertThat(untouchedAfterBoot.getCompletedAt()).isNull();
    }

    @Test
    void reconcileOrphanedSyncRuns_doesNothing_whenNoOrphanedRowsExist() {
        SyncRun completed = new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        Instant originalCompletedAt = Instant.parse("2026-01-01T00:05:00Z");
        completed.complete(true, originalCompletedAt);
        completed = syncRunRepository.save(completed);

        new SyncRunReconciler(syncRunRepository).reconcileOrphanedSyncRuns();

        SyncRun unchanged = syncRunRepository.findById(completed.getId()).orElseThrow();
        assertThat(unchanged.getSucceeded()).isTrue();
        assertThat(unchanged.getCompletedAt()).isEqualTo(originalCompletedAt);
    }
}
