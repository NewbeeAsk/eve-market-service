-- eve-046: the schema as Hibernate's ddl-auto=update built it up to eve-044, plus the partial
-- index SnapshotLatestMarker used to create at startup. From here on every schema change is a
-- new V<n>__description.sql file next to this one; never edit a migration that has already run.
--
-- Existing databases that predate Flyway (local eve_db) are not touched: they get a baseline at
-- version 1 (spring.flyway.baseline-on-migrate) and only migrations after V1 run there.
-- serial / bigserial keep the same sequence-backed ids those databases already have.

CREATE TABLE item (
    type_id         integer PRIMARY KEY,
    group_id        integer,
    name            varchar(255) NOT NULL,
    -- null = not fetched from ESI yet; ItemMasterSeeder backfills it.
    packaged_volume double precision
);

CREATE TABLE item_snapshot (
    id                serial PRIMARY KEY,
    buy_price         double precision,
    cash_flow         double precision,
    date              timestamp(6) without time zone,
    hub               varchar(255) NOT NULL DEFAULT 'jita',
    is_latest         boolean NOT NULL DEFAULT false,
    order_count       integer,
    percentage_profit double precision,
    -- null on buy-only snapshots (eve-044).
    sell_price        double precision,
    volume            double precision,
    item_type_id      integer NOT NULL,
    -- The name Hibernate generated on databases that predate Flyway, so it is the same everywhere.
    CONSTRAINT fkjivcky19e91ve6iwcix5eolm0 FOREIGN KEY (item_type_id) REFERENCES item (type_id)
);

CREATE INDEX idx_item_snapshot_item_hub_date ON item_snapshot (item_type_id, hub, date);
CREATE INDEX idx_item_snapshot_date ON item_snapshot (date);
-- Partial index: only the current row per (item, hub), so the dashboard read stays small however
-- long the history grows (eve-042). JPA's @Index cannot express the WHERE clause.
CREATE INDEX idx_item_snapshot_latest ON item_snapshot (hub) WHERE is_latest;

CREATE TABLE inter_hub_trade (
    id                 bigserial PRIMARY KEY,
    from_buy_price     double precision,
    from_cash_flow     double precision,
    from_hub           varchar(255) NOT NULL,
    from_sell_price    double precision,
    from_snapshot_at   timestamp(6) without time zone,
    instant_profit     double precision,
    instant_profit_pct double precision,
    order_profit       double precision,
    order_profit_pct   double precision,
    to_buy_price       double precision,
    to_cash_flow       double precision,
    to_hub             varchar(255) NOT NULL,
    to_sell_price      double precision,
    to_snapshot_at     timestamp(6) without time zone,
    trade_date         date NOT NULL,
    -- No foreign key on purpose (InterHubTrade: ConstraintMode.NO_CONSTRAINT).
    item_type_id       integer NOT NULL,
    CONSTRAINT uk_inter_hub_trade_day_item_route UNIQUE (trade_date, item_type_id, from_hub, to_hub)
);

CREATE INDEX idx_inter_hub_trade_route_date ON inter_hub_trade (from_hub, to_hub, trade_date);
CREATE INDEX idx_inter_hub_trade_item_route_date ON inter_hub_trade (item_type_id, from_hub, to_hub, trade_date);

CREATE TABLE sync_run (
    id           bigserial PRIMARY KEY,
    completed_at timestamp(6) with time zone,
    hub          varchar(255) NOT NULL DEFAULT 'jita',
    started_at   timestamp(6) with time zone NOT NULL,
    succeeded    boolean,
    trigger_type varchar(255) NOT NULL,
    CONSTRAINT sync_run_trigger_type_check CHECK (trigger_type IN ('MANUAL', 'SCHEDULED'))
);

-- Legacy: only ManageMarketInformationService.GetRegionsList writes it.
CREATE TABLE region (
    id             serial PRIMARY KEY,
    constellations varchar(255),
    description    varchar(255),
    name           varchar(255),
    region_id      integer
);
