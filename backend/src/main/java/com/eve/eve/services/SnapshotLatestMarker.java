package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * eve-042: maintains item_snapshot.is_latest - true on exactly one row per (item, hub), the one
 * with the highest id - so the dashboard reads the current rows through a small partial index
 * instead of running a max(id) subquery over the whole snapshot history on every request.
 *
 * Incremental: the newest row of a hub is always flagged, so every row with an id above the
 * hub's highest flagged id is new since the last mark. Only those rows' items are touched: their
 * old flag is cleared and their newest new row is flagged, in ONE transaction, so a dashboard
 * query never sees an item twice or not at all. An item that was not re-synced keeps its
 * previous latest row, exactly like the old max(id) semantics. With nothing flagged yet (a fresh
 * column, or after retention removed everything) the same statements flag the whole hub - which
 * is also the one-time backfill on startup.
 */
@Component
public class SnapshotLatestMarker {

    private static final Logger log = LoggerFactory.getLogger(SnapshotLatestMarker.class);

    // Partial index: only the ~16k current rows per hub, so it stays small however long the
    // history grows. JPA's @Index cannot express the WHERE clause, hence plain DDL here.
    static final String CREATE_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS idx_item_snapshot_latest ON item_snapshot (hub) WHERE is_latest";

    private static final String HIGHEST_FLAGGED_ID_SQL =
            "SELECT COALESCE(MAX(id), 0) FROM item_snapshot WHERE hub = ? AND is_latest";

    private static final String NEWEST_NEW_ROWS_CTE = """
            WITH newest AS (
                SELECT item_type_id, MAX(id) AS id
                FROM item_snapshot
                WHERE hub = ? AND id > ?
                GROUP BY item_type_id
            )
            """;

    private static final String UNFLAG_PREVIOUS_SQL = NEWEST_NEW_ROWS_CTE + """
            UPDATE item_snapshot s SET is_latest = false
            FROM newest n
            WHERE s.hub = ? AND s.item_type_id = n.item_type_id AND s.is_latest AND s.id <> n.id
            """;

    private static final String FLAG_NEWEST_SQL = NEWEST_NEW_ROWS_CTE + """
            UPDATE item_snapshot s SET is_latest = true
            FROM newest n
            WHERE s.id = n.id
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final EsiProperties esiProperties;
    private final boolean markOnStartup;

    public SnapshotLatestMarker(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                EsiProperties esiProperties,
                                @Value("${market.snapshot-latest.mark-on-startup:true}") boolean markOnStartup) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.esiProperties = esiProperties;
        this.markOnStartup = markOnStartup;
    }

    /**
     * Flags the newest snapshot per item for one hub. Synchronized: the startup backfill and a
     * sync finishing must not interleave their reads of the highest flagged id.
     *
     * @return how many items got a new latest row
     */
    public synchronized int markLatest(String hub) {
        long start = System.nanoTime();
        Integer flagged = transactionTemplate.execute(status -> {
            Long highestFlaggedId = jdbcTemplate.queryForObject(HIGHEST_FLAGGED_ID_SQL, Long.class, hub);
            jdbcTemplate.update(UNFLAG_PREVIOUS_SQL, hub, highestFlaggedId, hub);
            return jdbcTemplate.update(FLAG_NEWEST_SQL, hub, highestFlaggedId);
        });
        int count = flagged == null ? 0 : flagged;
        log.info("Hub {}: is_latest set on {} item(s) in {} ms", hub, count, (System.nanoTime() - start) / 1_000_000);
        return count;
    }

    /** Called after every hub sync; never throws (a failure is logged, the next sync retries). */
    public void markLatestSafely(String hub) {
        try {
            markLatest(hub);
        } catch (RuntimeException e) {
            log.error("Failed to update is_latest for hub {} - the dashboard keeps the previous latest rows", hub, e);
        }
    }

    /**
     * Creates the partial index and brings every hub's flags up to date (the one-time backfill
     * for rows saved before this column existed; a cheap no-op afterwards). Runs on the startup
     * thread right after the app is ready, so the window in which the dashboard shows no rows
     * after the very first deploy is as short as the backfill itself (~100k rows: about a second).
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!markOnStartup) {
            return;
        }
        jdbcTemplate.execute(CREATE_INDEX_SQL);
        for (EsiProperties.Hub hub : esiProperties.getHubs()) {
            markLatestSafely(hub.getSlug());
        }
    }
}
