package com.eve.eve.models;

import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.ColumnDefault;

import java.util.Date;

// One price snapshot per item per sync run. Multiple snapshots per day (and per item) are normal:
// running the market sync more than once a day is expected, so there is deliberately NO unique
// constraint on (item_type_id, date). The (item_type_id, hub, date) index backs history range
// queries, now additionally scoped by hub (eve-034: this table holds snapshots from 5 trade
// hubs, not just Jita, so "latest"/"history for this type_id" must never be computed across hubs).
@Entity
@Table(name = "item_snapshot",
        indexes = {
                @Index(name = "idx_item_snapshot_item_hub_date", columnList = "item_type_id, hub, date"),
                // eve-037: InterHubTradeBuilder reads one day of snapshots across all items.
                @Index(name = "idx_item_snapshot_date", columnList = "date")
        })
public class ItemSnapshot {

    @Id
    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Getter
    private Integer id;

    // EAGER, not LAZY: consumers dereference getItem() outside any open transaction.
    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "item_type_id", nullable = false)
    @Getter
    private Item item;

    @Getter
    @Column(name = "date")
    private Date date;

    @Getter
    @Column(name = "buyPrice")
    private Double buyPrice;

    @Getter
    @Column(name = "sellPrice")
    private Double sellPrice;

    @Getter
    @Column(name = "percentageProfit")
    private Double percentageProfit;

    @Column(name = "order_count")
    private Integer order_count;

    @Column(name = "volume")
    private Double volume;

    @Getter
    @Column(name = "cash_flow")
    private Double cashFlow;

    // eve-034: which of the 5 configured trade hubs (slug, e.g. "jita") this snapshot was
    // collected from. Not null: every real snapshot comes from exactly one hub.
    //
    // B-1 code-review fix: @ColumnDefault is required, not cosmetic. Without it, Hibernate's
    // ddl-auto=update emits `ALTER TABLE item_snapshot ADD COLUMN hub varchar(255) not null` with
    // no DEFAULT when migrating a pre-eve-034 table - Postgres rejects that against any table
    // that already has rows ("column \"hub\" ... contains null values"), which is exactly live
    // eve_db's situation. With @ColumnDefault, Hibernate emits
    // `... DEFAULT 'jita' NOT NULL`, which Postgres backfills correctly - also semantically
    // correct, since every pre-eve-034 row really is Jita data by definition. See
    // HubColumnDdlMigrationIntegrationTest for the regression test.
    @Getter
    @Column(name = "hub", nullable = false)
    @ColumnDefault("'jita'")
    private String hub;

    // eve-042: true on exactly one row per (item, hub) - its newest snapshot - so the dashboard
    // reads ~16k current rows through a small partial index (created by SnapshotLatestMarker:
    // JPA's @Index cannot express "WHERE is_latest") instead of a max(id) subquery over the whole
    // history. Set only by SnapshotLatestMarker after each hub sync; a newly saved snapshot is
    // false until then. @ColumnDefault for the same reason as hub above: adding a NOT NULL column
    // to a table that already has rows needs a DEFAULT.
    @Getter
    @Column(name = "is_latest", nullable = false)
    @ColumnDefault("false")
    private boolean latest = false;

    public ItemSnapshot(Item item, Date date, Double buyPrice, Double sellPrice, Double percentageProfit, Integer order_count, Double volume, Double cashFlow, String hub) {
        this.item = item;
        this.date = date;
        this.buyPrice = buyPrice;
        this.sellPrice = sellPrice;
        this.percentageProfit = percentageProfit;
        this.order_count = order_count;
        this.volume = volume;
        this.cashFlow = cashFlow;
        this.hub = hub;
    }

    public ItemSnapshot() {

    }
}
