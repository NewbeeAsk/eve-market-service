package com.eve.eve.services;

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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * eve-042: the daily retention task against the real eve_db_test Postgres - keeps the last 30
 * days (today included) of item_snapshot and inter_hub_trade and deletes older rows. "Today" is
 * pinned to 2026-12-16 with a fixed clock.
 */
@SpringBootTest
class DataRetentionServiceIntegrationTest {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;
    @Autowired private InterHubTradeRepository interHubTradeRepository;

    private DataRetentionService retention;
    private InterHubTradeBuilder builder;

    @BeforeEach
    void setUp() {
        cleanUp();
        Clock clock = Clock.fixed(TODAY.atTime(3, 30).atZone(ZONE).toInstant(), ZONE);
        retention = new DataRetentionService(jdbcTemplate, clock);
        builder = new InterHubTradeBuilder(jdbcTemplate, transactionTemplate, clock, false);
    }

    @AfterEach
    void cleanUp() {
        interHubTradeRepository.deleteAll();
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private void snapshot(Item item, String hub, LocalDateTime at) {
        itemSnapshotRepository.save(new ItemSnapshot(item, Date.from(at.atZone(ZONE).toInstant()),
                4.0, 5.0, 0.0, 1, 1.0, 100.0, hub));
    }

    private long snapshotsOn(LocalDate day) {
        return itemSnapshotRepository.findAll().stream()
                .filter(s -> s.getDate().toInstant().atZone(ZONE).toLocalDate().equals(day)).count();
    }

    private long interHubRowsOn(LocalDate day) {
        return interHubTradeRepository.findAll().stream().filter(t -> t.getTradeDate().equals(day)).count();
    }

    @Test
    void keepsThirtyDays_todayIncluded_andDeletesOlderSnapshotsAndInterHubRows() {
        Item tritanium = itemRepository.save(new Item(34, "Tritanium", 1));
        LocalDate tooOld = TODAY.minusDays(30);
        LocalDate oldestKept = TODAY.minusDays(29);
        for (LocalDate day : List.of(tooOld, oldestKept, TODAY)) {
            // 23:59 on the too-old day and 00:00 on the oldest kept day pin the boundary exactly.
            snapshot(tritanium, "jita", day.equals(tooOld) ? day.atTime(23, 59) : day.atStartOfDay());
            snapshot(tritanium, "amarr", day.atTime(12, 0));
            builder.rebuild(day);
        }

        int[] deleted = retention.purgeOldRows();

        assertThat(snapshotsOn(tooOld)).isZero();
        assertThat(snapshotsOn(oldestKept)).isEqualTo(2);
        assertThat(snapshotsOn(TODAY)).isEqualTo(2);
        assertThat(interHubRowsOn(tooOld)).isZero();
        assertThat(interHubRowsOn(oldestKept)).isEqualTo(2);
        assertThat(interHubRowsOn(TODAY)).isEqualTo(2);
        assertThat(deleted).containsExactly(2, 2);
    }

    @Test
    void purgeOldRowsSafely_runsDailyAt0330Utc_betweenTheMidnightAndSixOClockSyncs() throws NoSuchMethodException {
        Scheduled scheduled = DataRetentionService.class.getMethod("purgeOldRowsSafely").getAnnotation(Scheduled.class);

        assertThat(scheduled.zone()).isEqualTo("UTC");
        ZonedDateTime next = CronExpression.parse(scheduled.cron()).next(ZonedDateTime.parse("2026-12-17T10:00:00Z"));
        assertThat(next).isEqualTo(ZonedDateTime.parse("2026-12-18T03:30:00Z"));
    }
}
