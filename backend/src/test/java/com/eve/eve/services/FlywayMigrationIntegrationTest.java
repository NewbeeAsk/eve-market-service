package com.eve.eve.services;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * eve-046: the Flyway migrations, run against the real test database. On CI that database starts
 * empty, so this is the same path a new RDS instance takes; Hibernate's ddl-auto=validate in every
 * other context then proves the migrated schema matches the entities.
 */
class FlywayMigrationIntegrationTest {

    @Test
    void migrate_recordsV1AsApplied_andASecondRunAppliesNothing() throws Exception {
        TestDatabase.migrate();

        Flyway flyway = Flyway.configure()
                .dataSource(TestDatabase.url(), TestDatabase.username(), TestDatabase.password())
                .load();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("1");
        assertThat(flyway.info().current().getState().isApplied()).isTrue();
    }

    @Test
    void v1_createsThePartialLatestIndex_thatJpaCannotDeclare() throws Exception {
        TestDatabase.migrate();

        try (Connection connection = DriverManager.getConnection(
                     TestDatabase.url(), TestDatabase.username(), TestDatabase.password());
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_item_snapshot_latest'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).contains("(hub)").contains("WHERE is_latest");
        }
    }
}
