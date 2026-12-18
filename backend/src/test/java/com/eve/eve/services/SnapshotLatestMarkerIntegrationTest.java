package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * eve-042: SnapshotLatestMarker's SQL against the real eve_db_test Postgres - exactly one
 * is_latest row per (item, hub), the highest id, maintained incrementally after each sync.
 */
@SpringBootTest
class SnapshotLatestMarkerIntegrationTest {

    @Autowired private SnapshotLatestMarker marker;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;
    @Autowired private EsiProperties esiProperties;

    private Item rifter;
    private Item punisher;

    @BeforeEach
    void setUp() {
        cleanUp();
        rifter = itemRepository.save(new Item(587, "Rifter", 25));
        punisher = itemRepository.save(new Item(597, "Punisher", 25));
    }

    @AfterEach
    void cleanUp() {
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private ItemSnapshot save(Item item, String hub, double buy) {
        return itemSnapshotRepository.save(new ItemSnapshot(item, new Date(), buy, buy + 1, 0.0, 1, 1.0, 1.0, hub));
    }

    private List<Integer> latestIds(String hub) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM item_snapshot WHERE hub = ? AND is_latest ORDER BY id", Integer.class, hub);
    }

    @Test
    void newSnapshots_areNotLatest_untilMarked() {
        save(rifter, "jita", 1.0);

        assertThat(latestIds("jita")).isEmpty();
    }

    @Test
    void marksTheHighestIdPerItem_onAFreshHub_theStartupBackfillCase() {
        save(rifter, "jita", 1.0);
        ItemSnapshot rifterNewest = save(rifter, "jita", 2.0);
        ItemSnapshot punisherOnly = save(punisher, "jita", 3.0);

        int marked = marker.markLatest("jita");

        assertThat(marked).isEqualTo(2);
        assertThat(latestIds("jita")).containsExactly(rifterNewest.getId(), punisherOnly.getId());
    }

    @Test
    void afterTheNextSync_movesTheFlagToTheNewRow_andKeepsItemsThatWereNotResynced() {
        save(rifter, "jita", 1.0);
        ItemSnapshot punisherOld = save(punisher, "jita", 3.0);
        marker.markLatest("jita");

        // Next sync: only Rifter was saved again (Punisher lost a side, so no new row).
        ItemSnapshot rifterNew = save(rifter, "jita", 5.0);
        int marked = marker.markLatest("jita");

        assertThat(marked).isEqualTo(1);
        assertThat(latestIds("jita")).containsExactly(punisherOld.getId(), rifterNew.getId());
    }

    @Test
    void isScopedPerHub_aNewerRowInAnotherHubNeverTakesTheFlag() {
        ItemSnapshot jitaRow = save(rifter, "jita", 1.0);
        ItemSnapshot amarrRow = save(rifter, "amarr", 9.0);

        marker.markLatest("jita");

        assertThat(latestIds("jita")).containsExactly(jitaRow.getId());
        assertThat(latestIds("amarr")).isEmpty();

        marker.markLatest("amarr");

        assertThat(latestIds("amarr")).containsExactly(amarrRow.getId());
        assertThat(latestIds("jita")).containsExactly(jitaRow.getId());
    }

    @Test
    void markingAgainWithNothingNew_changesNothing() {
        ItemSnapshot row = save(rifter, "jita", 1.0);
        marker.markLatest("jita");

        int marked = marker.markLatest("jita");

        assertThat(marked).isZero();
        assertThat(latestIds("jita")).containsExactly(row.getId());
    }

    @Test
    void startup_marksEveryConfiguredHub_andThePartialIndexComesFromTheMigration() {
        ItemSnapshot jitaRow = save(rifter, "jita", 1.0);
        ItemSnapshot hekRow = save(punisher, "hek", 2.0);

        marker.onApplicationReady();

        assertThat(latestIds("jita")).containsExactly(jitaRow.getId());
        assertThat(latestIds("hek")).containsExactly(hekRow.getId());
        assertThat(esiProperties.getHubs()).extracting(EsiProperties.Hub::getSlug).contains("jita", "hek");
        String indexDef = jdbcTemplate.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_item_snapshot_latest'", String.class);
        assertThat(indexDef).contains("(hub)").contains("WHERE is_latest");
    }
}
