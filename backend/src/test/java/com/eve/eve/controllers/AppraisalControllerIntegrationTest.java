package com.eve.eve.controllers;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.repositories.InterHubTradeRepository;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import com.eve.eve.services.SnapshotLatestMarker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Date;
import java.util.Map;

import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * eve-043: POST /market/appraisal end to end against eve_db_test - real name lookup, real
 * is_latest snapshots per hub.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AppraisalControllerIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;
    @Autowired private InterHubTradeRepository interHubTradeRepository;
    @Autowired private SnapshotLatestMarker snapshotLatestMarker;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private Item tritanium;
    private Item rifter;

    @BeforeEach
    void setUp() {
        cleanUp();
        tritanium = itemRepository.save(new Item(34, "Tritanium", 18, 0.01));
        rifter = itemRepository.save(new Item(587, "Rifter", 25, 2500.0));
        // An unpublished copy sharing a name: the traded one must win.
        itemRepository.save(new Item(9_000_034, "Tritanium", 18, 0.01));
        itemRepository.save(new Item(40, "Megacyte", 18, null));

        Date earlier = new Date(System.currentTimeMillis() - 3_600_000);
        Date now = new Date();
        itemSnapshotRepository.save(new ItemSnapshot(tritanium, earlier, 3.0, 4.0, 0.0, 1, 1.0, 1.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(tritanium, now, 4.0, 5.0, 0.0, 1, 1.0, 1.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, now, 300_000.0, 400_000.0, 0.0, 1, 1.0, 1.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(tritanium, now, 10.0, 12.0, 0.0, 1, 1.0, 1.0, "amarr"));
        snapshotLatestMarker.markLatest("jita");
        snapshotLatestMarker.markLatest("amarr");
    }

    @AfterEach
    void cleanUp() {
        interHubTradeRepository.deleteAll();
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    private ResultActions appraise(String hub, String text) throws Exception {
        return mockMvc.perform(post("/market/appraisal")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("hub", hub, "text", text))));
    }

    @Test
    void valuesEachItemAtTheHubsLatestBuyAndSell_andAddsUpTheTotals() throws Exception {
        appraise("jita", "Tritanium\t1,000\tMineral\n2 x Rifter\ntritanium x 500\n")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hub").value("jita"))
                .andExpect(jsonPath("$.items", hasSize(2)))
                // Most valuable first: 2 Rifters, then 1,500 Tritanium (two lines merged).
                .andExpect(jsonPath("$.items[0].name").value("Rifter"))
                .andExpect(jsonPath("$.items[0].quantity").value(2))
                .andExpect(jsonPath("$.items[0].buyTotal").value(600_000.0))
                .andExpect(jsonPath("$.items[0].totalVolume").value(5000.0))
                .andExpect(jsonPath("$.items[1].typeId").value(34))
                .andExpect(jsonPath("$.items[1].quantity").value(1500))
                .andExpect(jsonPath("$.items[1].buyPrice").value(4.0))
                .andExpect(jsonPath("$.items[1].sellTotal").value(7500.0))
                .andExpect(jsonPath("$.buyTotal").value(606_000.0))
                .andExpect(jsonPath("$.sellTotal").value(807_500.0))
                .andExpect(jsonPath("$.splitTotal").value(706_750.0))
                .andExpect(jsonPath("$.volumeTotal", closeTo(5015.0, 1e-9)))
                .andExpect(jsonPath("$.unknownLines", hasSize(0)));
    }

    @Test
    void aBuyOnlyItem_isValuedAtItsBuyPrice_withNoSellPrice() throws Exception {
        // eve-044: the sync now stores items that only have buy orders at the hub.
        Item dogtag = itemRepository.save(new Item(12, "Guristas Outlaw Dogtag", 1, 0.1));
        itemSnapshotRepository.save(new ItemSnapshot(dogtag, new Date(), 90.0, null, null, null, null, null, "jita"));
        snapshotLatestMarker.markLatest("jita");

        appraise("jita", "Guristas Outlaw Dogtag*\t6")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].buyTotal").value(540.0))
                .andExpect(jsonPath("$.items[0].sellPrice").value(nullValue()))
                .andExpect(jsonPath("$.buyTotal").value(540.0))
                .andExpect(jsonPath("$.sellTotal").value(0.0));
    }

    @Test
    void anotherHubUsesThatHubsPrices() throws Exception {
        appraise("amarr", "Tritanium 10")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].buyTotal").value(100.0));
    }

    @Test
    void reportsUnknownLines_andKeepsItemsWithoutAPriceOrVolumeWithNulls() throws Exception {
        appraise("jita", "Megacyte 3\nNot A Real Item 5")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].name").value("Megacyte"))
                .andExpect(jsonPath("$.items[0].buyPrice").value(nullValue()))
                .andExpect(jsonPath("$.items[0].totalVolume").value(nullValue()))
                .andExpect(jsonPath("$.buyTotal").value(0.0))
                .andExpect(jsonPath("$.unknownLines[0]").value("Not A Real Item 5"));
    }

    @Test
    void rejectsAnUnknownHubAndAnEmptyList() throws Exception {
        appraise("nowhere", "Tritanium").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Unknown hub")));
        appraise("jita", "   ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Paste at least one item"));
    }
}
