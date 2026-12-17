package com.eve.eve.services;

import com.eve.eve.models.InterHubTrade;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.InterHubTradeRepository;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * eve-037: InterHubTradeBuilder's SQL against the real eve_db_test Postgres (no mocks): which
 * snapshots it picks, the 1.0 ISK fallback, the profit formulas, same-day re-runs and the
 * 30-day retention. "Today" is pinned to 2026-12-16 with a fixed clock.
 */
@SpringBootTest
class InterHubTradeBuilderIntegrationTest {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;
    @Autowired private InterHubTradeRepository interHubTradeRepository;

    private InterHubTradeBuilder builder;

    @BeforeEach
    void setUp() {
        cleanUp();
        Clock clock = Clock.fixed(TODAY.atTime(15, 0).atZone(ZONE).toInstant(), ZONE);
        builder = new InterHubTradeBuilder(jdbcTemplate, transactionTemplate, clock, false);
    }

    @AfterEach
    void cleanUp() {
        interHubTradeRepository.deleteAll();
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private Item item(int typeId, String name) {
        return itemRepository.save(new Item(typeId, name, 1));
    }

    private void snapshot(Item item, String hub, LocalDateTime at, double buy, double sell, double cashFlow) {
        itemSnapshotRepository.save(new ItemSnapshot(item, Date.from(at.atZone(ZONE).toInstant()),
                buy, sell, 0.0, 1, 1.0, cashFlow, hub));
    }

    private InterHubTrade row(LocalDate day, String from, String to, int typeId) {
        return interHubTradeRepository.findAll().stream()
                .filter(t -> t.getTradeDate().equals(day) && t.getFromHub().equals(from) && t.getToHub().equals(to)
                        && t.getItem().getType_id() == typeId)
                .findFirst().orElse(null);
    }

    private long rowsOn(LocalDate day) {
        return interHubTradeRepository.findAll().stream().filter(t -> t.getTradeDate().equals(day)).count();
    }

    @Test
    void buildsBothDirections_withPricesProfitsAndTurnovers() {
        Item tritanium = item(34, "Tritanium");
        snapshot(tritanium, "jita", TODAY.atTime(12, 0), 4.0, 5.0, 100.0);
        snapshot(tritanium, "amarr", TODAY.atTime(12, 5), 6.0, 8.0, 50.0);

        int written = builder.rebuild(TODAY);

        assertThat(written).isEqualTo(2);
        InterHubTrade jitaToAmarr = row(TODAY, "jita", "amarr", 34);
        assertThat(jitaToAmarr.getFromBuyPrice()).isEqualTo(4.0);
        assertThat(jitaToAmarr.getFromSellPrice()).isEqualTo(5.0);
        assertThat(jitaToAmarr.getToBuyPrice()).isEqualTo(6.0);
        assertThat(jitaToAmarr.getToSellPrice()).isEqualTo(8.0);
        // Instant: Amarr buy - Jita sell = 1, of 5. Order: Amarr sell - Jita buy = 4, of 4.
        assertThat(jitaToAmarr.getInstantProfit()).isEqualTo(1.0);
        assertThat(jitaToAmarr.getInstantProfitPct()).isCloseTo(20.0, within(1e-9));
        assertThat(jitaToAmarr.getOrderProfit()).isEqualTo(4.0);
        assertThat(jitaToAmarr.getOrderProfitPct()).isCloseTo(100.0, within(1e-9));
        assertThat(jitaToAmarr.getFromCashFlow()).isEqualTo(100.0);
        assertThat(jitaToAmarr.getToCashFlow()).isEqualTo(50.0);
        assertThat(jitaToAmarr.getFromSnapshotAt()).isEqualTo(TODAY.atTime(12, 0));
        assertThat(jitaToAmarr.getToSnapshotAt()).isEqualTo(TODAY.atTime(12, 5));

        InterHubTrade amarrToJita = row(TODAY, "amarr", "jita", 34);
        assertThat(amarrToJita.getInstantProfitPct()).isCloseTo(-50.0, within(1e-9));
        assertThat(amarrToJita.getOrderProfitPct()).isCloseTo(-100.0 / 6, within(1e-9));
    }

    @Test
    void theOneIskNoOrdersFallback_becomesNoPrice_andNoProfitIsComputedFromIt() {
        Item tritanium = item(34, "Tritanium");
        snapshot(tritanium, "jita", TODAY.atTime(12, 0), 1.0, 5.0, 100.0);
        snapshot(tritanium, "amarr", TODAY.atTime(12, 5), 6.0, 1.0, 50.0);

        builder.rebuild(TODAY);

        InterHubTrade jitaToAmarr = row(TODAY, "jita", "amarr", 34);
        assertThat(jitaToAmarr.getFromBuyPrice()).isNull();
        assertThat(jitaToAmarr.getToSellPrice()).isNull();
        assertThat(jitaToAmarr.getOrderProfit()).isNull();
        assertThat(jitaToAmarr.getOrderProfitPct()).isNull();
        assertThat(jitaToAmarr.getInstantProfitPct()).isCloseTo(20.0, within(1e-9));
    }

    private void buyOnlySnapshot(Item item, String hub, LocalDateTime at, double buy) {
        itemSnapshotRepository.save(new ItemSnapshot(item, Date.from(at.atZone(ZONE).toInstant()),
                buy, null, null, null, null, null, hub));
    }

    @Test
    void aBuyOnlyHub_isASellDestination_andAPairWithNoTradeAtAllGetsNoRow() {
        // eve-044: Amarr only has buy orders for the dogtag. Buying at Jita's sell and selling
        // into Amarr's buy is a real trade; Amarr -> Jita can still be an order trade.
        Item dogtag = item(12, "Guristas Outlaw Dogtag");
        snapshot(dogtag, "jita", TODAY.atTime(12, 0), 80.0, 100.0, 10.0);
        buyOnlySnapshot(dogtag, "amarr", TODAY.atTime(12, 5), 130.0);
        // Both hubs buy-only: neither direction has a trade, so no rows at all.
        Item keycard = item(13, "Kepheur's Keycard");
        buyOnlySnapshot(keycard, "jita", TODAY.atTime(12, 0), 5.0);
        buyOnlySnapshot(keycard, "amarr", TODAY.atTime(12, 5), 6.0);

        assertThat(builder.rebuild(TODAY)).isEqualTo(2);

        InterHubTrade jitaToAmarr = row(TODAY, "jita", "amarr", 12);
        assertThat(jitaToAmarr.getInstantProfitPct()).isCloseTo(30.0, within(1e-9));
        assertThat(jitaToAmarr.getOrderProfit()).isNull();
        assertThat(jitaToAmarr.getToSellPrice()).isNull();
        InterHubTrade amarrToJita = row(TODAY, "amarr", "jita", 12);
        assertThat(amarrToJita.getInstantProfit()).isNull();
        assertThat(amarrToJita.getOrderProfit()).isCloseTo(-30.0, within(1e-9));
        assertThat(row(TODAY, "jita", "amarr", 13)).isNull();
    }

    @Test
    void anItemOnlyOneHubHasThatDay_getsNoRow() {
        Item tritanium = item(34, "Tritanium");
        snapshot(tritanium, "jita", TODAY.atTime(12, 0), 4.0, 5.0, 100.0);
        snapshot(tritanium, "amarr", TODAY.minusDays(1).atTime(12, 0), 6.0, 8.0, 50.0);

        assertThat(builder.rebuild(TODAY)).isZero();
    }

    @Test
    void usesEachHubsLatestSnapshotOfThatDay_andIgnoresOtherDays() {
        Item tritanium = item(34, "Tritanium");
        snapshot(tritanium, "jita", TODAY.minusDays(1).atTime(23, 0), 4.0, 2.0, 100.0);
        snapshot(tritanium, "jita", TODAY.atTime(8, 0), 4.0, 5.0, 100.0);
        snapshot(tritanium, "jita", TODAY.atTime(14, 0), 4.0, 4.5, 100.0);
        snapshot(tritanium, "jita", TODAY.plusDays(1).atTime(0, 30), 4.0, 3.0, 100.0);
        snapshot(tritanium, "amarr", TODAY.atTime(10, 0), 6.0, 8.0, 50.0);

        builder.rebuild(TODAY);

        assertThat(row(TODAY, "jita", "amarr", 34).getFromSellPrice()).isEqualTo(4.5);
    }

    @Test
    void rebuildingTheSameDay_replacesItsRows_insteadOfAddingMore() {
        Item tritanium = item(34, "Tritanium");
        snapshot(tritanium, "jita", TODAY.atTime(12, 0), 4.0, 5.0, 100.0);
        snapshot(tritanium, "amarr", TODAY.atTime(12, 5), 6.0, 8.0, 50.0);
        builder.rebuild(TODAY);

        snapshot(tritanium, "amarr", TODAY.atTime(16, 0), 7.0, 9.0, 50.0);
        builder.rebuild(TODAY);

        assertThat(rowsOn(TODAY)).isEqualTo(2);
        assertThat(row(TODAY, "jita", "amarr", 34).getToSellPrice()).isEqualTo(9.0);
    }

    @Test
    void rebuild_leavesOlderDaysAlone_retentionIsDataRetentionServicesJob() {
        // eve-042: deleting rows past the 30-day window moved to DataRetentionService (see
        // DataRetentionServiceIntegrationTest); a rebuild only replaces its own day.
        Item tritanium = item(34, "Tritanium");
        for (LocalDate day : List.of(TODAY.minusDays(40), TODAY)) {
            snapshot(tritanium, "jita", day.atTime(12, 0), 4.0, 5.0, 100.0);
            snapshot(tritanium, "amarr", day.atTime(12, 5), 6.0, 8.0, 50.0);
        }

        builder.rebuild(TODAY.minusDays(40));
        builder.rebuild(TODAY);

        assertThat(rowsOn(TODAY.minusDays(40))).isEqualTo(2);
        assertThat(rowsOn(TODAY)).isEqualTo(2);
    }

    @Test
    void backfill_buildsEveryDayOfTheWindowThatHasSnapshots() {
        Item tritanium = item(34, "Tritanium");
        for (LocalDate day : List.of(TODAY.minusDays(40), TODAY.minusDays(1), TODAY)) {
            snapshot(tritanium, "jita", day.atTime(12, 0), 4.0, 5.0, 100.0);
            snapshot(tritanium, "amarr", day.atTime(12, 5), 6.0, 8.0, 50.0);
        }

        builder.backfillRecentDays();

        assertThat(rowsOn(TODAY)).isEqualTo(2);
        assertThat(rowsOn(TODAY.minusDays(1))).isEqualTo(2);
        assertThat(rowsOn(TODAY.minusDays(40))).isZero();
    }
}
