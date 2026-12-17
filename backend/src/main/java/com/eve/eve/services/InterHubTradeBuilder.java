package com.eve.eve.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * eve-037: precomputes the Inter-Hub Trading table from item_snapshot, so the page never
 * compares hubs on the fly.
 *
 * For one day it takes each hub's latest snapshot of each item that day and joins every hub with
 * every other hub on the item: 5 hubs give 20 directed routes. Only items that both hubs of a
 * route have a snapshot for that day get a row. It all runs as one INSERT ... SELECT inside
 * Postgres (about 90k rows a day, a few seconds, no ESI calls).
 *
 * The day's rows are deleted and rebuilt in one transaction, so running it again the same day
 * replaces the rows instead of duplicating them, and a reader never sees a half-built day. Rows
 * older than {@link #RETENTION_DAYS} are deleted daily by DataRetentionService (eve-042).
 *
 * Runs after every finished sync (see ManageMarketInformationService.TryStartSync), and once
 * at startup for the last 30 days when the table is empty (first deploy).
 */
@Service
public class InterHubTradeBuilder {

    private static final Logger log = LoggerFactory.getLogger(InterHubTradeBuilder.class);

    /** Days of rows kept, today included - the shared retention window (eve-042). */
    public static final int RETENTION_DAYS = DataRetentionService.RETENTION_DAYS;

    // The sync stores 1.0 ISK for a side with no orders (eve-032 fallback): NULLIF turns that
    // back into "no price", so no profit is ever computed from it. eve-044: a buy-only snapshot
    // has sell_price null; a pair is kept only when at least one of its two trades has prices. Percentages divide by the
    // buying price; NULLIF(.., 0) only guards against a zero price.
    private static final String INSERT_DAY_SQL = """
            WITH latest AS (
                SELECT DISTINCT ON (s.item_type_id, s.hub)
                       s.item_type_id,
                       s.hub,
                       NULLIF(s.buy_price, 1.0)  AS buy,
                       NULLIF(s.sell_price, 1.0) AS sell,
                       s.cash_flow,
                       s.date                    AS snapshot_at
                FROM item_snapshot s
                WHERE s.date >= ? AND s.date < ?
                ORDER BY s.item_type_id, s.hub, s.id DESC
            )
            INSERT INTO inter_hub_trade (trade_date, item_type_id, from_hub, to_hub,
                                         from_buy_price, from_sell_price, to_buy_price, to_sell_price,
                                         instant_profit, instant_profit_pct, order_profit, order_profit_pct,
                                         from_cash_flow, to_cash_flow, from_snapshot_at, to_snapshot_at)
            SELECT ?, f.item_type_id, f.hub, t.hub,
                   f.buy, f.sell, t.buy, t.sell,
                   t.buy - f.sell, (t.buy - f.sell) / NULLIF(f.sell, 0) * 100,
                   t.sell - f.buy, (t.sell - f.buy) / NULLIF(f.buy, 0) * 100,
                   f.cash_flow, t.cash_flow, f.snapshot_at, t.snapshot_at
            FROM latest f
            JOIN latest t ON t.item_type_id = f.item_type_id AND t.hub <> f.hub
            WHERE (t.buy IS NOT NULL AND f.sell IS NOT NULL) OR (t.sell IS NOT NULL AND f.buy IS NOT NULL)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final boolean backfillOnStartup;

    @Autowired
    public InterHubTradeBuilder(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                @Value("${market.inter-hub.backfill-on-startup:true}") boolean backfillOnStartup) {
        this(jdbcTemplate, transactionTemplate, Clock.systemDefaultZone(), backfillOnStartup);
    }

    InterHubTradeBuilder(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate, Clock clock,
                         boolean backfillOnStartup) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.backfillOnStartup = backfillOnStartup;
    }

    /**
     * Today in the JVM's zone, the same zone item_snapshot.date is written in (Hibernate stores
     * a java.util.Date as the JVM's wall-clock time; the container runs in UTC).
     */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /**
     * Rebuilds one day's rows. Old rows are deleted by DataRetentionService (eve-042), not here.
     * Synchronized, with the transaction opened inside the lock,
     * so the post-sync rebuild and the startup backfill can never interleave on the same day.
     *
     * @return the number of rows written for {@code day}
     */
    public synchronized int rebuild(LocalDate day) {
        Integer inserted = transactionTemplate.execute(status -> {
            jdbcTemplate.update("DELETE FROM inter_hub_trade WHERE trade_date = ?", Date.valueOf(day));
            int rows = jdbcTemplate.update(INSERT_DAY_SQL,
                    Timestamp.valueOf(day.atStartOfDay()),
                    Timestamp.valueOf(day.plusDays(1).atStartOfDay()),
                    Date.valueOf(day));
            return rows;
        });
        return inserted == null ? 0 : inserted;
    }

    /**
     * The post-sync hook: rebuilds today. Never throws, because a failure here must not turn a
     * finished sync into a failed one or keep the sync guard from being released.
     */
    public void rebuildTodaySafely() {
        LocalDate day = today();
        try {
            long started = System.currentTimeMillis();
            int rows = rebuild(day);
            log.info("Inter-hub trade rows rebuilt for {}: {} rows in {} ms", day, rows, System.currentTimeMillis() - started);
        } catch (RuntimeException e) {
            log.error("Inter-hub trade rebuild for {} failed; the page keeps the previous data", day, e);
        }
    }

    /**
     * Builds every day of the retention window that has snapshots, oldest first. Used once at
     * startup when the table is empty, so the page and its history work right after the first
     * deploy instead of waiting for the next sync.
     */
    public void backfillRecentDays() {
        LocalDate oldest = today().minusDays(RETENTION_DAYS - 1);
        List<LocalDate> days = jdbcTemplate.queryForList(
                "SELECT DISTINCT CAST(date AS date) FROM item_snapshot WHERE date >= ? ORDER BY 1",
                LocalDate.class, Timestamp.valueOf(oldest.atStartOfDay()));
        for (LocalDate day : days) {
            int rows = rebuild(day);
            log.info("Inter-hub trade backfill: {} rows for {}", rows, day);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void backfillIfEmpty() {
        if (!backfillOnStartup) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                Boolean empty = jdbcTemplate.queryForObject(
                        "SELECT NOT EXISTS (SELECT 1 FROM inter_hub_trade)", Boolean.class);
                if (Boolean.TRUE.equals(empty)) {
                    backfillRecentDays();
                }
            } catch (RuntimeException e) {
                log.error("Inter-hub trade startup backfill failed", e);
            }
        }, "inter-hub-backfill");
        thread.setDaemon(true);
        thread.start();
    }
}
