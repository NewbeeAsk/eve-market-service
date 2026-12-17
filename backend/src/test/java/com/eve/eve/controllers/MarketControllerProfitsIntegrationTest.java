package com.eve.eve.controllers;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import com.eve.eve.services.SnapshotLatestMarker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Date;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises GET /market/profits end to end against the real {@code eve_db_test} database with
 * no mocking (Anti-Mock rule): real query string -> real controller -> real service -> real
 * Postgres. MarketControllerProfitsTest covers controller-level request/param wiring with a
 * mocked service for fast, focused coverage; this class proves the whole path actually works.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MarketControllerProfitsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemSnapshotRepository itemSnapshotRepository;

    // eve-042: the dashboard reads is_latest rows, set by a sync right after saving.
    @Autowired
    private SnapshotLatestMarker snapshotLatestMarker;

    @BeforeEach
    void clearItems() {
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    @AfterEach
    void cleanupItems() {
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private void saveItemWithSnapshot(int typeId, int groupId, String name, double buyPrice, double sellPrice,
                                       double percentageProfit, Date date, int orderCount, double volume, double cashFlow) {
        Item item = itemRepository.save(new Item(typeId, name, groupId));
        itemSnapshotRepository.save(new ItemSnapshot(item, date, buyPrice, sellPrice, percentageProfit, orderCount, volume, cashFlow, "jita"));
        snapshotLatestMarker.markLatest("jita");
    }

    @Test
    void getProfits_leavesOutItemsWhoseLatestSnapshotIsBuyOnly_viaRealHttpRequest() throws Exception {
        // eve-044: an item with only buy orders at the hub has no spread to trade.
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);
        Item dogtag = itemRepository.save(new Item(2, "Guristas Outlaw Dogtag", 1));
        itemSnapshotRepository.save(new ItemSnapshot(dogtag, new Date(), 90.0, null, null, null, null, null, "jita"));
        snapshotLatestMarker.markLatest("jita");

        mockMvc.perform(get("/market/profits"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void getProfits_filtersByQ_viaRealHttpRequest() throws Exception {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rookie Ship", 10.0, 20.0, 10.0, new Date(), 1, 1.0, 20.0);

        mockMvc.perform(get("/market/profits").param("q", "rift"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void getProfits_sortsByDailyCashFlowDescending_viaRealHttpRequest() throws Exception {
        saveItemWithSnapshot(1, 1, "Item One", 10.0, 20.0, 5.0, new Date(), 1, 1.0, 50.0);
        saveItemWithSnapshot(2, 1, "Item Two", 10.0, 20.0, 90.0, new Date(), 1, 1.0, 10.0);
        saveItemWithSnapshot(3, 1, "Item Three", 10.0, 20.0, 40.0, new Date(), 1, 1.0, 30.0);

        mockMvc.perform(get("/market/profits").param("sort", "dailyCashFlow").param("order", "desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].name").value("Item One"))
                .andExpect(jsonPath("$.content[1].name").value("Item Three"))
                .andExpect(jsonPath("$.content[2].name").value("Item Two"));
    }

    @Test
    void getProfits_returns400_whenSortIsInvalid_viaRealHttpRequest() throws Exception {
        mockMvc.perform(get("/market/profits").param("sort", "notAField"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("sort must be one of")));
    }

    @Test
    void getProfits_returns400_whenOrderIsInvalid_viaRealHttpRequest() throws Exception {
        mockMvc.perform(get("/market/profits").param("order", "sideways"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("order must be asc or desc"));
    }

    @Test
    void getProfits_filtersByBuyPriceRange_viaRealHttpRequest() throws Exception {
        saveItemWithSnapshot(1, 1, "Item A", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Item B", 20.0, 30.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(3, 1, "Item C", 30.0, 40.0, 50.0, new Date(), 1, 1.0, 20.0);

        mockMvc.perform(get("/market/profits").param("buyPriceMin", "15.0").param("buyPriceMax", "25.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Item B"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void getProfits_returns400_whenBuyPriceMinGreaterThanMax_viaRealHttpRequest() throws Exception {
        mockMvc.perform(get("/market/profits").param("buyPriceMin", "50.0").param("buyPriceMax", "10.0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("buyPriceMin must not be greater than buyPriceMax"));
    }
}
