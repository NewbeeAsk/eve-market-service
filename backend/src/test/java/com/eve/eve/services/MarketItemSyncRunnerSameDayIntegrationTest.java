package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression test for the "running the sync multiple times per day is normal" requirement: proves
 * against the real eve_db_test database that two full MarketItemSyncRunner.run() calls executed
 * back to back (necessarily on the same calendar day) both succeed and both persist their own
 * ItemSnapshot row for the same type_id, against the single seeded Item master, with no unique-
 * constraint violation and no row collapsing. Uses FakeEsiMarketClient (Anti-Mock rule: fakes only
 * the external ESI HTTP boundary) and the real ItemRepository/ItemSnapshotRepository beans from
 * @DataJpaTest.
 *
 * @Transactional(NOT_SUPPORTED) at the class level, plus an explicit @AfterEach deleteAll(),
 * REQUIRED here, unlike ItemSnapshotRepositoryTest: MarketItemSyncRunner.run() submits its
 * saves to a separate ExecutorService thread pool, whose worker threads use their own DB
 * connections, not the one @DataJpaTest would otherwise bind this test method's transaction to -
 * so those saves commit immediately and survive @DataJpaTest's normal per-test rollback. A plain
 * @AfterEach deleteAll() does NOT fix this: inside @DataJpaTest's default transaction, the delete
 * itself would be rolled back along with everything else, leaving the leaked rows in place.
 * Suspending the transaction (NOT_SUPPORTED) makes the cleanup delete actually commit (found
 * 2026-11-19: without this, every run of this test permanently leaked rows into eve_db_test,
 * corrupting any later test that counts findAll() on a second run of the suite).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MarketItemSyncRunnerSameDayIntegrationTest {

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemSnapshotRepository itemSnapshotRepository;

    @AfterEach
    void cleanUp() {
        // Child rows first: item_snapshot.item_type_id references item.
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    // eve-034: run() now takes the resolved hub explicitly - matches the station this test's
    // FakeEsiMarketClient OrderDetail fixtures implicitly use (via FakeEsiMarketClient's own
    // default "60003760" literal for its bulk order-book orders).
    private static final EsiProperties.Hub JITA_HUB = new EsiProperties.Hub("jita", "Jita", 60003760L, 10000002);

    private static EsiProperties properties() {
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setMaxConcurrentTypeIdPulls(2);
        properties.getConcurrency().setMaxSyncDurationMillis(60_000);
        return properties;
    }

    @Test
    void run_twiceBackToBack_bothSucceedAndBothPersistTheirOwnRow_forTheSameTypeId() {
        itemRepository.save(new Item(555, "Item-555", 1));
        FakeEsiMarketClient fakeClient = new FakeEsiMarketClient(
                Map.of(1, List.of(555)), Set.of(), Set.of(), 0, new EsiRateLimitHeaders(100, 60));
        MarketItemSyncRunner runner = new MarketItemSyncRunner(
                fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties());

        runner.run(JITA_HUB);
        runner.run(JITA_HUB);

        List<Item> masters = itemRepository.findAll().stream()
                .filter(item -> item.getType_id() == 555)
                .toList();
        assertThat(masters).hasSize(1);
        List<ItemSnapshot> snapshots = itemSnapshotRepository.findAll().stream()
                .filter(snapshot -> snapshot.getItem().getType_id() == 555)
                .toList();
        assertThat(snapshots).hasSize(2);
    }
}
