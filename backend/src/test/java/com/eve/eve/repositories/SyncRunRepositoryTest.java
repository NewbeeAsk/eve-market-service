package com.eve.eve.repositories;

import com.eve.eve.models.SyncRun;
import com.eve.eve.models.SyncTriggerType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises SyncRunRepository against the real eve_db_test Postgres database (Anti-Mock rule: no
 * DB mocking) - this project has no embedded/in-memory DB dependency, so
 * AutoConfigureTestDatabase.Replace.NONE keeps @DataJpaTest pointed at the real datasource
 * configured in src/test/resources/application.properties, the same database
 * MarketControllerProfitsIntegrationTest uses.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SyncRunRepositoryTest {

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
    void findAllByOrderByStartedAtDesc_returnsRowsNewestFirst() {
        SyncRun oldest = new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        SyncRun middle = new SyncRun(Instant.parse("2026-01-02T00:00:00Z"), SyncTriggerType.SCHEDULED, "jita");
        SyncRun newest = new SyncRun(Instant.parse("2026-01-03T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        syncRunRepository.save(oldest);
        syncRunRepository.save(middle);
        syncRunRepository.save(newest);

        Page<SyncRun> page = syncRunRepository.findAllByOrderByStartedAtDesc(PageRequest.of(0, 10));

        assertThat(page.getContent()).hasSize(3);
        assertThat(page.getContent().get(0).getStartedAt()).isEqualTo(newest.getStartedAt());
        assertThat(page.getContent().get(1).getStartedAt()).isEqualTo(middle.getStartedAt());
        assertThat(page.getContent().get(2).getStartedAt()).isEqualTo(oldest.getStartedAt());
    }

    @Test
    void findAllByCompletedAtIsNullAndStartedAtBefore_returnsOnlyNullCompletedRowsStartedBeforeCutoff() {
        Instant cutoff = Instant.parse("2026-01-02T12:00:00Z");
        SyncRun orphanedBeforeCutoff = new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        SyncRun completed = new SyncRun(Instant.parse("2026-01-02T00:00:00Z"), SyncTriggerType.SCHEDULED, "jita");
        completed.complete(true, Instant.parse("2026-01-02T00:05:00Z"));
        SyncRun runningAfterCutoff = new SyncRun(Instant.parse("2026-01-03T00:00:00Z"), SyncTriggerType.MANUAL, "jita");
        syncRunRepository.save(orphanedBeforeCutoff);
        syncRunRepository.save(completed);
        syncRunRepository.save(runningAfterCutoff);

        List<SyncRun> orphanedRows = syncRunRepository.findAllByCompletedAtIsNullAndStartedAtBefore(cutoff);

        assertThat(orphanedRows).hasSize(1);
        assertThat(orphanedRows.get(0).getStartedAt()).isEqualTo(orphanedBeforeCutoff.getStartedAt());
        assertThat(orphanedRows.get(0).getCompletedAt()).isNull();
    }

    @Test
    void save_persistsAndReturnsTheGivenHub_roundTrip() {
        SyncRun syncRun = new SyncRun(Instant.parse("2026-01-01T00:00:00Z"), SyncTriggerType.MANUAL, "amarr");

        SyncRun saved = syncRunRepository.save(syncRun);
        SyncRun reloaded = syncRunRepository.findById(saved.getId()).orElseThrow();

        assertThat(reloaded.getHub()).isEqualTo("amarr");
    }
}
