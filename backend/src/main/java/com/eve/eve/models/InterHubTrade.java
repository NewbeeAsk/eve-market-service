package com.eve.eve.models;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * eve-037: one precomputed hub-to-hub comparison row per (day, item, From hub, To hub), built by
 * {@link com.eve.eve.services.InterHubTradeBuilder} from that day's latest item_snapshot of each
 * hub. Rows are never written by JPA: the builder inserts them with one SQL statement, and this
 * entity only reads them. Kept for 30 days.
 *
 * Prices are NULL where the hub had no order on that side (the sync's 1.0 ISK fallback is mapped
 * to NULL), and a profit is NULL whenever one of its two prices is. Profits:
 * - instant: buy from the From hub's sell orders, sell into the To hub's buy orders;
 * - order: place a buy order in From, place a sell order in To.
 *
 * No foreign key to item: the integration tests of other features clear the item table between
 * tests, and a constraint here would make that fail whenever a row of this table is left behind.
 */
@Entity
@Table(name = "inter_hub_trade",
        uniqueConstraints = @UniqueConstraint(name = "uk_inter_hub_trade_day_item_route",
                columnNames = {"trade_date", "item_type_id", "from_hub", "to_hub"}),
        indexes = {
                @Index(name = "idx_inter_hub_trade_route_date", columnList = "from_hub, to_hub, trade_date"),
                @Index(name = "idx_inter_hub_trade_item_route_date", columnList = "item_type_id, from_hub, to_hub, trade_date")
        })
@Getter
public class InterHubTrade {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "trade_date", nullable = false)
    private LocalDate tradeDate;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "item_type_id", nullable = false, foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
    private Item item;

    @Column(name = "from_hub", nullable = false)
    private String fromHub;

    @Column(name = "to_hub", nullable = false)
    private String toHub;

    @Column(name = "from_buy_price")
    private Double fromBuyPrice;

    @Column(name = "from_sell_price")
    private Double fromSellPrice;

    @Column(name = "to_buy_price")
    private Double toBuyPrice;

    @Column(name = "to_sell_price")
    private Double toSellPrice;

    @Column(name = "instant_profit")
    private Double instantProfit;

    @Column(name = "instant_profit_pct")
    private Double instantProfitPct;

    @Column(name = "order_profit")
    private Double orderProfit;

    @Column(name = "order_profit_pct")
    private Double orderProfitPct;

    @Column(name = "from_cash_flow")
    private Double fromCashFlow;

    @Column(name = "to_cash_flow")
    private Double toCashFlow;

    @Column(name = "from_snapshot_at")
    private LocalDateTime fromSnapshotAt;

    @Column(name = "to_snapshot_at")
    private LocalDateTime toSnapshotAt;

    public InterHubTrade() {
    }
}
