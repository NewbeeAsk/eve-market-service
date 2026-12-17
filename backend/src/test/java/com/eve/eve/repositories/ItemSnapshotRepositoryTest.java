package com.eve.eve.repositories;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.transaction.TestTransaction;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises ItemSnapshotRepository against the real eve_db_test Postgres database (no DB mocking).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ItemSnapshotRepositoryTest {

    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;

    @AfterEach
    void cleanUp() {
        // Child rows first: item_snapshot.item_type_id references item. Needed because one test
        // commits for real (see getItem_isReadableWithNoOpenTransaction...), so rollback alone
        // does not clear it.
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    @Test
    void save_succeeds_whenSameItemAndDateDuplicateAnExistingSnapshot() {
        Item item = itemRepository.save(placeholderItem(42, "Rifter"));
        Date sameDate = new Date(1_700_000_000_000L);
        itemSnapshotRepository.save(new ItemSnapshot(item, sameDate, 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));

        ItemSnapshot second = itemSnapshotRepository.save(
                new ItemSnapshot(item, sameDate, 11.0, 21.0, 90.0, 1, 1.0, 11.0, "jita"));

        assertThat(second.getItem().getType_id()).isEqualTo(42);
        assertThat(itemSnapshotRepository.findAll()).hasSize(2);
    }

    @Test
    void getItem_isReadableWithNoOpenTransaction_provingTheAssociationIsEager() {
        Item item = itemRepository.save(placeholderItem(7, "Scout"));
        ItemSnapshot saved = itemSnapshotRepository.save(
                new ItemSnapshot(item, new Date(), 1.0, 2.0, 100.0, 1, 1.0, 1.0, "jita"));
        Integer snapshotId = saved.getId();
        // Commit (not the default rollback) so the row is visible to the findById below, which runs
        // after the transaction has ended. Cleaned up in @AfterEach.
        TestTransaction.flagForCommit();
        TestTransaction.end();

        ItemSnapshot reloaded = itemSnapshotRepository.findById(snapshotId).orElseThrow();
        assertThat(reloaded.getItem().getName()).isEqualTo("Scout");
    }

    @Test
    void findHistorySince_returnsOnlyMatchingTypeId_orderedOldestFirst() {
        Item rifter = itemRepository.save(placeholderItem(1, "Rifter"));
        Item rookieShip = itemRepository.save(placeholderItem(2, "Rookie Ship"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(2), 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(1), 11.0, 21.0, 90.0, 1, 1.0, 11.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(0), 12.0, 22.0, 80.0, 1, 1.0, 12.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rookieShip, daysAgo(0), 5.0, 6.0, 20.0, 1, 1.0, 1.0, "jita"));

        List<ItemSnapshot> result = itemSnapshotRepository.findHistorySince(1, "jita", daysAgo(10));

        assertThat(result).hasSize(3);
        assertThat(result).extracting(ItemSnapshot::getBuyPrice).containsExactly(10.0, 11.0, 12.0);
        assertThat(result).allMatch(s -> s.getItem().getType_id() == 1);
    }

    @Test
    void findHistorySince_excludesRowsOlderThanTheCutoff() {
        Item item = itemRepository.save(placeholderItem(3, "Old Item"));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(30), 1.0, 2.0, 100.0, 1, 1.0, 1.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(1), 2.0, 3.0, 50.0, 1, 1.0, 2.0, "jita"));

        List<ItemSnapshot> result = itemSnapshotRepository.findHistorySince(3, "jita", daysAgo(7));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getBuyPrice()).isEqualTo(2.0);
    }

    @Test
    void findHistorySince_returnsEmptyList_whenTypeIdHasNoRows() {
        assertThat(itemSnapshotRepository.findHistorySince(999, "jita", daysAgo(7))).isEmpty();
    }

    @Test
    void save_persistsAndReturnsTheGivenHub_roundTrip() {
        Item item = itemRepository.save(placeholderItem(50, "Punisher"));

        ItemSnapshot saved = itemSnapshotRepository.save(
                new ItemSnapshot(item, new Date(), 1.0, 2.0, 100.0, 1, 1.0, 1.0, "amarr"));
        ItemSnapshot reloaded = itemSnapshotRepository.findById(saved.getId()).orElseThrow();

        assertThat(reloaded.getHub()).isEqualTo("amarr");
    }

    @Test
    void findHistorySince_excludesRowsOfTheSameTypeIdFromADifferentHub() {
        // eve-034 core regression: two hubs can both legitimately hold snapshots for the same
        // type_id - a hub-scoped history query must not blend them together.
        Item item = itemRepository.save(placeholderItem(51, "Punisher"));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(1), 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(0), 99.0, 199.0, 1.0, 1, 1.0, 99.0, "amarr"));

        List<ItemSnapshot> result = itemSnapshotRepository.findHistorySince(51, "jita", daysAgo(10));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getBuyPrice()).isEqualTo(10.0);
        assertThat(result.get(0).getHub()).isEqualTo("jita");
    }

    private static Item placeholderItem(Integer typeId, String name) {
        // group_id is irrelevant to these tests.
        return new Item(typeId, name, 1);
    }

    private static Date daysAgo(int days) {
        return Date.from(Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS));
    }
}
