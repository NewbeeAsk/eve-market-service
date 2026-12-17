package com.eve.eve.services;

import com.eve.eve.EveApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-1 code-review regression test: ItemSnapshot.hub / SyncRun.hub are
 * {@code @Column(nullable = false)}. Without an {@code @ColumnDefault}, Hibernate's
 * ddl-auto=update emits {@code ALTER TABLE ... ADD COLUMN hub varchar(255) not null} with no
 * DEFAULT when migrating a table that predates eve-034 - Postgres rejects that against a table
 * that already has rows ("column \"hub\" of relation ... contains null values"), which is exactly
 * live eve_db's situation (item_snapshot/sync_run both have pre-existing rows from
 * eve-031/eve-032/eve-014 history).
 *
 * This reproduces the real migration path directly: each test recreates one table in its exact
 * pre-eve-034 shape (column types/nullability confirmed via information_schema against the real
 * eve_db_test schema before this fix - see this card's review notes), seeds one row into it (as
 * if from a sync that ran before "hub" existed), then boots a real Spring context - the same
 * ddl-auto=update migration path the live backend runs on startup - and asserts it succeeds
 * WITHOUT manually dropping the table first, and that the pre-existing row's hub was backfilled
 * to "jita" (every pre-eve-034 row really is Jita data, by definition).
 *
 * Confirmed RED against the pre-fix code (ItemSnapshot.hub / SyncRun.hub with no
 * {@code @ColumnDefault}): both tests below failed with the real Postgres error quoted above,
 * surfacing through Spring Boot's context-startup failure. Confirmed GREEN once
 * {@code @ColumnDefault("'jita'")} was added to both fields - this is the gap that let the bug
 * slip through: every pre-existing test in this suite always started from an empty eve_db_test
 * table (no pre-existing rows), so the NOT-NULL-add-to-a-non-empty-table path was never exercised
 * before this test existed.
 */
class HubColumnDdlMigrationIntegrationTest {

    private static final String DB_URL = TestDatabase.url();
    private static final String DB_USER = TestDatabase.username();
    private static final String DB_PASSWORD = TestDatabase.password();

    @Test
    void ddlAutoUpdate_addsHubColumnAndBackfillsJita_toAnItemSnapshotTableWithAPreExistingRow() throws Exception {
        recreateItemSnapshotTableInPreEve034ShapeWithOneRow();

        ConfigurableApplicationContext context = bootContext();
        try {
            assertThat(queryItemSnapshotHub()).isEqualTo("jita");
        } finally {
            context.close();
            // Found while verifying this test: a raw-JDBC INSERT commits for real (not bound to
            // any Spring-managed transaction this suite could roll back), so the seeded row leaks
            // permanently into eve_db_test and corrupts an unrelated unscoped-count assertion in
            // ItemSnapshotRepositoryTest (same class of test-isolation bug eve-015's
            // MarketItemSyncRunnerSameDayIntegrationTest hit, for the same underlying reason).
            deleteItemSnapshotFixtureRow();
        }
    }

    @Test
    void ddlAutoUpdate_addsHubColumnAndBackfillsJita_toASyncRunTableWithAPreExistingRow() throws Exception {
        recreateSyncRunTableInPreEve034ShapeWithOneRow();

        ConfigurableApplicationContext context = bootContext();
        try {
            assertThat(querySyncRunHub()).isEqualTo("jita");
        } finally {
            context.close();
            // Same leak risk as the item_snapshot test above - clean up the seeded row so it
            // doesn't linger in eve_db_test for later test classes.
            deleteSyncRunFixtureRow();
        }
    }

    private ConfigurableApplicationContext bootContext() {
        return new SpringApplicationBuilder(EveApplication.class)
                .properties("spring.main.web-application-type=none")
                .run();
    }

    private void recreateItemSnapshotTableInPreEve034ShapeWithOneRow() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS item_snapshot");
            statement.execute("DELETE FROM item WHERE type_id = 90001");
            statement.execute("INSERT INTO item (type_id, name, group_id) VALUES (90001, 'Pre-eve-034 Item', 1)");
            // Exact pre-eve-034 shape (no hub column) - confirmed against the real eve_db_test
            // schema via information_schema before this fix.
            statement.execute("CREATE TABLE item_snapshot (" +
                    "id SERIAL PRIMARY KEY, " +
                    "buy_price DOUBLE PRECISION, " +
                    "cash_flow DOUBLE PRECISION, " +
                    "date TIMESTAMP, " +
                    "order_count INTEGER, " +
                    "percentage_profit DOUBLE PRECISION, " +
                    "sell_price DOUBLE PRECISION, " +
                    "volume DOUBLE PRECISION, " +
                    "item_type_id INTEGER NOT NULL REFERENCES item(type_id))");
            statement.execute("INSERT INTO item_snapshot (buy_price, cash_flow, date, order_count, " +
                    "percentage_profit, sell_price, volume, item_type_id) VALUES " +
                    "(1.0, 2.0, now(), 1, 50.0, 2.0, 1.0, 90001)");
        }
    }

    private void recreateSyncRunTableInPreEve034ShapeWithOneRow() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS sync_run");
            // Exact pre-eve-034 shape (no hub column) - confirmed against the real eve_db_test
            // schema via information_schema before this fix.
            statement.execute("CREATE TABLE sync_run (" +
                    "id BIGSERIAL PRIMARY KEY, " +
                    "completed_at TIMESTAMPTZ, " +
                    "started_at TIMESTAMPTZ NOT NULL, " +
                    "succeeded BOOLEAN, " +
                    "trigger_type VARCHAR(255) NOT NULL)");
            // Already completed (not left "running"), so SyncRunReconciler's
            // ApplicationReadyEvent listener (which only touches completed_at IS NULL rows) never
            // mutates this row - keeps this test's assertion isolated to the migration itself.
            statement.execute("INSERT INTO sync_run (completed_at, started_at, succeeded, trigger_type) " +
                    "VALUES (now(), now() - interval '1 minute', true, 'MANUAL')");
        }
    }

    private void deleteItemSnapshotFixtureRow() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM item_snapshot WHERE item_type_id = 90001");
            statement.execute("DELETE FROM item WHERE type_id = 90001");
        }
    }

    private void deleteSyncRunFixtureRow() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            // This test's own recreateSyncRunTableInPreEve034ShapeWithOneRow() dropped and
            // recreated sync_run from scratch, so the single row it seeded is the only row that
            // can exist at this point - safe to delete unconditionally rather than tracking an id.
            statement.execute("DELETE FROM sync_run WHERE trigger_type = 'MANUAL'");
        }
    }

    private String queryItemSnapshotHub() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT hub FROM item_snapshot WHERE item_type_id = 90001")) {
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getString("hub");
            }
        }
    }

    private String querySyncRunHub() throws Exception {
        try (Connection connection = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT hub FROM sync_run ORDER BY id DESC LIMIT 1")) {
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getString("hub");
            }
        }
    }
}
