package com.eve.eve.controllers;

import com.eve.eve.models.dto.SyncRunDto;
import com.eve.eve.models.dto.SyncRunsPageDto;
import com.eve.eve.services.ItemHistoryService;
import com.eve.eve.services.ItemOrderBookService;
import com.eve.eve.services.MarketHistoryService;
import com.eve.eve.services.ManageMarketInformationService;
import com.eve.eve.services.MarketGroupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Mirrors MarketControllerProfitsTest's request/param-wiring coverage (mocked service) for the
 * new GET /market/sync/history endpoint.
 */
@WebMvcTest(MarketController.class)
class MarketControllerSyncHistoryTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ManageMarketInformationService manageMarketInformationService;

    // MarketController's constructor now also requires ItemHistoryService (eve-015's new
    // endpoint) - unused by this class's tests, but @WebMvcTest needs it mocked to construct the
    // controller bean at all, since ItemHistoryService (a @Service) is outside this web slice.
    @MockBean
    private ItemHistoryService itemHistoryService;

    // MarketController's constructor now also requires MarketGroupService (eve-022's new
    // GET /market/groups endpoint) - unused by this class's tests, but @WebMvcTest needs it
    // mocked to construct the controller bean at all, same reasoning as itemHistoryService above.
    @MockBean
    private MarketGroupService marketGroupService;

    // eve-023's new GET /market/items/{type_id}/orders endpoint - unused by this class's tests,
    // but @WebMvcTest needs it mocked to construct the controller bean at all, same recurring
    // reasoning as every prior controller dependency addition in this project.
    @MockBean
    private ItemOrderBookService itemOrderBookService;

    // eve-035's GET /market/items/{type_id}/market-history endpoint - mocked only so @WebMvcTest
    // can construct the controller bean.
    @MockBean
    private MarketHistoryService marketHistoryService;

    @Test
    void getSyncHistory_usesDefaultPageAndSize_whenNoParamsGiven() throws Exception {
        SyncRunDto dto = new SyncRunDto(1L, "2026-11-18T10:00:00Z", "2026-11-18T10:05:00Z", 300000L, true, "MANUAL", "jita");
        SyncRunsPageDto page = new SyncRunsPageDto(List.of(dto), 0, 20, 1);
        when(manageMarketInformationService.GetSyncHistory(0, 20)).thenReturn(page);

        mockMvc.perform(get("/market/sync/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(1))
                .andExpect(jsonPath("$.content[0].startedAt").value("2026-11-18T10:00:00Z"))
                .andExpect(jsonPath("$.content[0].completedAt").value("2026-11-18T10:05:00Z"))
                .andExpect(jsonPath("$.content[0].durationMillis").value(300000))
                .andExpect(jsonPath("$.content[0].succeeded").value(true))
                .andExpect(jsonPath("$.content[0].triggerType").value("MANUAL"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1));

        verify(manageMarketInformationService).GetSyncHistory(0, 20);
    }

    @Test
    void getSyncHistory_passesExplicitPageAndSize_whenParamsGiven() throws Exception {
        SyncRunsPageDto page = new SyncRunsPageDto(List.of(), 2, 10, 0);
        when(manageMarketInformationService.GetSyncHistory(2, 10)).thenReturn(page);

        mockMvc.perform(get("/market/sync/history").param("page", "2").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(10));

        verify(manageMarketInformationService).GetSyncHistory(2, 10);
    }

    @Test
    void getSyncHistory_capsSizeAt100_whenRequestedSizeExceedsMax() throws Exception {
        SyncRunsPageDto page = new SyncRunsPageDto(List.of(), 0, 100, 0);
        when(manageMarketInformationService.GetSyncHistory(0, 100)).thenReturn(page);

        mockMvc.perform(get("/market/sync/history").param("size", "500"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetSyncHistory(0, 100);
    }

    @Test
    void getSyncHistory_returns400_whenPageIsNegative() throws Exception {
        mockMvc.perform(get("/market/sync/history").param("page", "-1"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(manageMarketInformationService);
    }

    @Test
    void getSyncHistory_returns400_whenSizeIsZero() throws Exception {
        mockMvc.perform(get("/market/sync/history").param("size", "0"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(manageMarketInformationService);
    }
}
