package com.eve.eve.controllers;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.repositories.SyncRunRepository;
import com.eve.eve.services.ManageMarketInformationService;
import com.eve.eve.services.MarketItemSyncRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * eve-041: manual sync (POST /market/sync) is disabled, so the run is started the way the
 * scheduler starts it - ManageMarketInformationService.TryStartSync(hub, SCHEDULED) - and then read
 * back over real HTTP from GET /market/sync/history.
 *
 * Exercises the full start sync -> GET /market/sync/history round trip against the real
 * eve_db_test Postgres database (Anti-Mock rule: no DB mocking) - real controller, real service,
 * real SyncRunRepository, real Postgres. The one substitution is MarketItemSyncRunner, replaced
 * by a hand-written fake subclass (a test double this test controls, not a mock of the DB or of
 * the class under test) so the test does not make real network calls to esi.evetech.net, matching
 * the same substitution strategy as FakeEsiMarketClient elsewhere in this project's test suite.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MarketControllerSyncHistoryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SyncRunRepository syncRunRepository;

    @Autowired
    private ManageMarketInformationService manageMarketInformationService;

    @TestConfiguration
    static class FastSyncTestConfig {
        @Bean
        @Primary
        MarketItemSyncRunner fastMarketItemSyncRunner() {
            return new MarketItemSyncRunner(null, null, null, null, null) {
                @Override
                public List<OrderDetail> run(EsiProperties.Hub hub) {
                    return new ArrayList<>();
                }
            };
        }
    }

    @BeforeEach
    void clearSyncRuns() {
        syncRunRepository.deleteAll();
    }

    @AfterEach
    void cleanupSyncRuns() {
        syncRunRepository.deleteAll();
    }

    @Test
    void scheduledSync_thenGetSyncHistory_returnsCompletedRun_viaRealHttpRoundTrip() throws Exception {
        assertThat(manageMarketInformationService.TryStartSync("jita", SyncTriggerType.SCHEDULED)).isTrue();

        boolean completed = false;
        for (int attempt = 0; attempt < 100 && !completed; attempt++) {
            boolean anyCompleted = syncRunRepository.findAllByOrderByStartedAtDesc(PageRequest.of(0, 1))
                    .getContent().stream().anyMatch(run -> run.getCompletedAt() != null);
            if (anyCompleted) {
                completed = true;
            } else {
                Thread.sleep(50);
            }
        }
        assertThat(completed).isTrue();

        mockMvc.perform(get("/market/sync/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].triggerType").value("SCHEDULED"))
                .andExpect(jsonPath("$.content[0].succeeded").value(true))
                .andExpect(jsonPath("$.content[0].startedAt").isNotEmpty())
                .andExpect(jsonPath("$.content[0].completedAt").isNotEmpty())
                .andExpect(jsonPath("$.content[0].durationMillis").isNumber())
                .andExpect(jsonPath("$.totalElements").value(1));
    }
}
