package com.eve.eve.services;

import com.eve.eve.EveApplication;
import com.eve.eve.models.SyncTriggerType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves SyncRunReconciler.reconcileOrphanedSyncRuns() actually runs automatically when a real
 * Spring Boot application context starts up (its @EventListener(ApplicationReadyEvent.class)
 * wiring), not just when invoked directly - the gap SyncRunReconcilerTest (a @DataJpaTest that
 * calls the method by hand) cannot cover on its own.
 *
 * A row is inserted via a raw JDBC connection, against the same real eve_db_test Postgres
 * database the rest of this suite uses (Anti-Mock rule), BEFORE the application context is
 * built - this simulates exactly the live defect being fixed: a previous JVM died mid-sync,
 * leaving a sync_run row with completed_at IS NULL for the next JVM instance to find at startup.
 * The context is built fresh inside the test method (instead of via a class-level
 * @SpringBootTest, whose shared context would already be past ApplicationReadyEvent by the time
 * any @Test method runs) so the real startup event pipeline fires against that pre-existing
 * orphaned row.
 */
class SyncRunReconcilerApplicationReadyIntegrationTest {

    private static final String DB_URL = TestDatabase.url();
    private static final String DB_USER = TestDatabase.username();
    private static final String DB_PASSWORD = TestDatabase.password();

    @Test
    void applicationReadyEvent_reconciles_preExistingOrphanedSyncRunRow() throws Exception {
        long orphanId = insertOrphanedSyncRunRow();

        ConfigurableApplicationContext context = new SpringApplicationBuilder(EveApplication.class)
                .properties("spring.main.web-application-type=none")
                .run();
        try {
            assertThat(isReconciledFailed(orphanId)).isTrue();
        } finally {
            context.close();
            deleteSyncRunRow(orphanId);
        }
    }

    private long insertOrphanedSyncRunRow() throws Exception {
        // eve-046: on a fresh database (CI) no context has run the migrations yet.
        TestDatabase.migrate();
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO sync_run (started_at, trigger_type, hub) VALUES (?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            statement.setTimestamp(1, Timestamp.from(Instant.now().minusSeconds(60)));
            statement.setString(2, SyncTriggerType.MANUAL.name());
            // eve-034: hub is now a required (NOT NULL) column.
            statement.setString(3, "jita");
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private boolean isReconciledFailed(long id) throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT completed_at, succeeded FROM sync_run WHERE id = ?")) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                Timestamp completedAt = resultSet.getTimestamp("completed_at");
                boolean succeeded = resultSet.getBoolean("succeeded");
                return completedAt != null && !succeeded;
            }
        }
    }

    private void deleteSyncRunRow(long id) throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             PreparedStatement statement = connection.prepareStatement("DELETE FROM sync_run WHERE id = ?")) {
            statement.setLong(1, id);
            statement.executeUpdate();
        }
    }
}
