package com.eve.eve.controllers;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.InterHubTradeRepository;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import com.eve.eve.services.InterHubTradeBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * eve-037: GET /market/inter-hub and its history endpoint end to end, against rows the real
 * builder wrote into eve_db_test from real snapshots.
 */
@SpringBootTest
@AutoConfigureMockMvc
class InterHubTradeControllerIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;
    @Autowired private InterHubTradeRepository interHubTradeRepository;
    @Autowired private InterHubTradeBuilder builder;

    private LocalDate today;

    @BeforeEach
    void setUp() {
        cleanUp();
        today = builder.today();
    }

    @AfterEach
    void cleanUp() {
        interHubTradeRepository.deleteAll();
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private void snapshot(Item item, String hub, LocalDateTime at, double buy, double sell, double cashFlow) {
        itemSnapshotRepository.save(new ItemSnapshot(item, Date.from(at.atZone(ZoneId.systemDefault()).toInstant()),
                buy, sell, 0.0, 1, 1.0, cashFlow, hub));
    }

    /**
     * Jita -> Amarr order profit %: Paladin 20, Orca 10, Junk 10000 (0.01 buy order), Rifter 50
     * (tiny turnover), Microwarpdrive 159000 (a lone 319M sell order at Amarr, over 3x Jita's sell).
     */
    private void seedToday() {
        LocalDateTime noon = today.atTime(12, 0);
        Item paladin = itemRepository.save(new Item(1, "Paladin", 1));
        snapshot(paladin, "jita", noon, 100.0, 110.0, 5_000.0);
        snapshot(paladin, "amarr", noon, 105.0, 120.0, 2_000.0);
        Item orca = itemRepository.save(new Item(2, "Orca", 1));
        snapshot(orca, "jita", noon, 200.0, 210.0, 9_000.0);
        snapshot(orca, "amarr", noon, 190.0, 220.0, 3_000.0);
        Item junk = itemRepository.save(new Item(3, "Junk Blueprint", 1));
        snapshot(junk, "jita", noon, 0.01, 1_000.0, 50_000.0);
        snapshot(junk, "amarr", noon, 0.5, 1.01, 9_000.0);
        Item rifter = itemRepository.save(new Item(4, "Rifter", 1));
        snapshot(rifter, "jita", noon, 10.0, 11.0, 10.0);
        snapshot(rifter, "amarr", noon, 9.0, 15.0, 10.0);
        Item mwd = itemRepository.save(new Item(5, "50MN Microwarpdrive I", 1));
        snapshot(mwd, "jita", noon, 200_400.0, 400_600.0, 41_000_000.0);
        snapshot(mwd, "amarr", noon, 24_890.0, 319_000_000.0, 9_000_000.0);
        builder.rebuild(today);
    }

    @Test
    void listsTheRoute_byOrderProfitPercentDescending_hidingJunkOrdersByDefault() throws Exception {
        seedToday();

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.content[1].name").value("Paladin"))
                .andExpect(jsonPath("$.content[1].fromBuyPrice").value(100.0))
                .andExpect(jsonPath("$.content[1].toSellPrice").value(120.0))
                .andExpect(jsonPath("$.content[1].orderProfitPct").value(20.0))
                .andExpect(jsonPath("$.content[1].fromTurnover").value(5000.0))
                .andExpect(jsonPath("$.content[2].name").value("Orca"))
                .andExpect(jsonPath("$.tradeDate").value(today.toString()))
                .andExpect(jsonPath("$.fromDataAt").value(notNullValue()))
                .andExpect(jsonPath("$.toDataAt").value(notNullValue()));
    }

    @Test
    void hideJunkFalse_showsTheJunkBuyAndSellOrderRows() throws Exception {
        seedToday();

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr").param("hideJunk", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.content[0].name").value("50MN Microwarpdrive I"))
                .andExpect(jsonPath("$.content[1].name").value("Junk Blueprint"));
    }

    @Test
    void filtersByProfitAndTurnoverRanges_andByName() throws Exception {
        seedToday();

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr")
                        .param("orderProfitPctMin", "15").param("fromTurnoverMin", "1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Paladin"));

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr")
                        .param("instantProfitPctMax", "-5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.content[1].name").value("Orca"));

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr").param("q", "ORC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Orca"));
    }

    @Test
    void sortsByTheRequestedColumn() throws Exception {
        seedToday();

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr")
                        .param("sort", "toTurnover").param("order", "asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.content[1].name").value("Paladin"))
                .andExpect(jsonPath("$.content[2].name").value("Orca"));

        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr").param("sort", "name"))
                .andExpect(jsonPath("$.content[0].name").value("Orca"));
    }

    @Test
    void theReverseRouteIsItsOwnList() throws Exception {
        seedToday();

        mockMvc.perform(get("/market/inter-hub").param("from", "amarr").param("to", "jita"))
                .andExpect(status().isOk())
                // Amarr buy -> Jita sell: Rifter 2/9, Orca 20/190, Paladin 5/105; Junk's Amarr buy is junk.
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.content[1].name").value("Orca"))
                .andExpect(jsonPath("$.content[1].orderProfitPct").value(new org.hamcrest.number.IsCloseTo(10.526315789, 1e-6)));
    }

    @Test
    void aRouteWithNoRowsYet_answersAnEmptyPage() throws Exception {
        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "hek"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.tradeDate").value(nullValue()));
    }

    @Test
    void rejectsInvalidQueries() throws Exception {
        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "jita"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("different")));
        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "nowhere"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("nowhere")));
        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr").param("sort", "bogus"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/market/inter-hub").param("from", "jita").param("to", "amarr")
                        .param("orderProfitPctMin", "10").param("orderProfitPctMax", "5"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/market/inter-hub").param("from", "jita"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void history_returnsTheItemsDailyRowsForTheRoute_oldestFirst() throws Exception {
        Item paladin = itemRepository.save(new Item(1, "Paladin", 1));
        LocalDate yesterday = today.minusDays(1);
        snapshot(paladin, "jita", yesterday.atTime(12, 0), 90.0, 100.0, 4_000.0);
        snapshot(paladin, "amarr", yesterday.atTime(12, 0), 95.0, 117.0, 1_000.0);
        snapshot(paladin, "jita", today.atTime(12, 0), 100.0, 110.0, 5_000.0);
        snapshot(paladin, "amarr", today.atTime(12, 0), 105.0, 120.0, 2_000.0);
        builder.rebuild(yesterday);
        builder.rebuild(today);

        mockMvc.perform(get("/market/inter-hub/items/1/history").param("from", "jita").param("to", "amarr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.typeId").value(1))
                .andExpect(jsonPath("$.name").value("Paladin"))
                .andExpect(jsonPath("$.points.length()").value(2))
                .andExpect(jsonPath("$.points[0].date").value(yesterday.toString()))
                .andExpect(jsonPath("$.points[0].orderProfitPct").value(30.0))
                .andExpect(jsonPath("$.points[1].date").value(today.toString()))
                .andExpect(jsonPath("$.points[1].toSellPrice").value(120.0));

        mockMvc.perform(get("/market/inter-hub/items/1/history").param("from", "jita").param("to", "amarr").param("days", "1"))
                .andExpect(jsonPath("$.points.length()").value(1));
        mockMvc.perform(get("/market/inter-hub/items/1/history").param("from", "jita").param("to", "amarr").param("days", "31"))
                .andExpect(status().isBadRequest());
    }
}
