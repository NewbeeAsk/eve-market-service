package com.eve.eve.controllers;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises GET /market/items/{type_id}/history end to end against the real eve_db_test database
 * with no mocking (Anti-Mock rule): real HTTP request -> real controller -> real
 * ItemHistoryService -> real ItemSnapshotRepository -> real Postgres. Proves persisted
 * ItemSnapshot rows (against their seeded Item master) round trip through the endpoint correctly
 * ordered (oldest first) and correctly filtered by type_id and date window.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MarketControllerItemHistoryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemSnapshotRepository itemSnapshotRepository;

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

    private static Date daysAgo(int days) {
        return Date.from(Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS));
    }

    @Test
    void getItemHistory_returnsPersistedRows_orderedOldestFirst_viaRealHttpRequest() throws Exception {
        Item rifter = itemRepository.save(new Item(77, "Rifter", 1));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(2), 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(1), 12.0, 22.0, 83.0, 1, 1.0, 12.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(0), 14.0, 24.0, 71.0, 1, 1.0, 14.0, "jita"));
        Item other = itemRepository.save(new Item(88, "Other Ship", 1));
        itemSnapshotRepository.save(new ItemSnapshot(other, daysAgo(0), 1.0, 2.0, 100.0, 1, 1.0, 1.0, "jita"));

        mockMvc.perform(get("/market/items/77/history").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].name").value("Rifter"))
                .andExpect(jsonPath("$[0].buyPrice").value(10.0))
                .andExpect(jsonPath("$[1].buyPrice").value(12.0))
                .andExpect(jsonPath("$[2].buyPrice").value(14.0));
    }

    @Test
    void getItemHistory_skipsBuyOnlySnapshots_viaRealHttpRequest() throws Exception {
        // eve-044: a day whose snapshot had no sell order is not a point of the price/profit chart.
        Item rifter = itemRepository.save(new Item(77, "Rifter", 1));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(2), 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(1), 11.0, null, null, null, null, null, "jita"));

        mockMvc.perform(get("/market/items/77/history").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].sellPrice").value(20.0));
    }

    @Test
    void getItemHistory_returns200WithEmptyList_whenTypeIdHasNeverBeenSynced_viaRealHttpRequest() throws Exception {
        mockMvc.perform(get("/market/items/123456/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void getItemHistory_returns400_whenDaysIsInvalid_viaRealHttpRequest() throws Exception {
        mockMvc.perform(get("/market/items/77/history").param("days", "0"))
                .andExpect(status().isBadRequest());
    }
}
