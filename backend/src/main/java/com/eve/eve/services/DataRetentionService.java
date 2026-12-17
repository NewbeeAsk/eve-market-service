package com.eve.eve.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;

/**
 * eve-042: one daily task that keeps the last {@link #RETENTION_DAYS} days (today included) of
 * item_snapshot and inter_hub_trade and deletes everything older - without it item_snapshot
 * grows by ~160k rows a day (5 hubs, 4 syncs a day) forever.
 *
 * Runs at 03:30 UTC, between the 00:00 and 06:00 syncs. Days are counted on the JVM's own clock,
 * the same wall clock the sync stamps snapshots with (see InterHubTradeBuilder.today()). An item
 * whose newest snapshot is older than the window drops off the dashboard with it: its data is
 * over a month stale.
 */
@Service
public class DataRetentionService {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionService.class);

    /** Days of rows kept, today included. */
    public static final int RETENTION_DAYS = 30;

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    @Autowired
    public DataRetentionService(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, Clock.systemDefaultZone());
    }

    // Test seam: a fixed clock.
    DataRetentionService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "UTC")
    public void purgeOldRowsSafely() {
        try {
            purgeOldRows();
        } catch (RuntimeException e) {
            log.error("Data retention purge failed - old rows stay until the next run", e);
        }
    }

    /** Deletes rows older than the retention window; returns {snapshots deleted, inter-hub rows deleted}. */
    public int[] purgeOldRows() {
        LocalDate oldestKept = LocalDate.now(clock).minusDays(RETENTION_DAYS - 1);
        long start = System.nanoTime();
        int snapshots = jdbcTemplate.update("DELETE FROM item_snapshot WHERE date < ?",
                Timestamp.valueOf(oldestKept.atStartOfDay()));
        int interHub = jdbcTemplate.update("DELETE FROM inter_hub_trade WHERE trade_date < ?",
                Date.valueOf(oldestKept));
        log.info("Data retention: kept {} onwards, deleted {} item_snapshot and {} inter_hub_trade row(s) in {} ms",
                oldestKept, snapshots, interHub, (System.nanoTime() - start) / 1_000_000);
        return new int[] {snapshots, interHub};
    }
}
