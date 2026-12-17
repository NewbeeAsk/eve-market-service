package com.eve.eve.controllers;

import com.eve.eve.models.dto.ItemHistoryPointDto;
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
 * Mirrors MarketControllerProfitsTest's/MarketControllerSyncHistoryTest's request/param-wiring
 * coverage (mocked service) for the new GET /market/items/{type_id}/history endpoint.
 */
@WebMvcTest(MarketController.class)
class MarketControllerItemHistoryTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ManageMarketInformationService manageMarketInformationService;

    @MockBean
    private ItemHistoryService itemHistoryService;

    // MarketController's constructor now also requires MarketGroupService (eve-022's new
    // GET /market/groups endpoint) - unused by this class's tests, but @WebMvcTest needs it
    // mocked to construct the controller bean at all, same reasoning noted for siblings of this
    // test class (e.g. MarketControllerSyncHistoryTest's itemHistoryService mock).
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
    void getItemHistory_usesDefaultDaysOf7_whenNoDaysParamGiven() throws Exception {
        ItemHistoryPointDto point = new ItemHistoryPointDto("Rifter", "2026-11-18T00:00:00Z", 10.0, 20.0, 100.0, 10.0);
        when(itemHistoryService.getHistory(42, 7, "jita")).thenReturn(List.of(point));

        mockMvc.perform(get("/market/items/42/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Rifter"))
                .andExpect(jsonPath("$[0].date").value("2026-11-18T00:00:00Z"))
                .andExpect(jsonPath("$[0].buyPrice").value(10.0))
                .andExpect(jsonPath("$[0].sellPrice").value(20.0))
                .andExpect(jsonPath("$[0].percentageProfit").value(100.0))
                .andExpect(jsonPath("$[0].cashFlow").value(10.0));

        verify(itemHistoryService).getHistory(42, 7, "jita");
    }

    @Test
    void getItemHistory_passesExplicitDaysParam_whenGiven() throws Exception {
        when(itemHistoryService.getHistory(42, 30, "jita")).thenReturn(List.of());

        mockMvc.perform(get("/market/items/42/history").param("days", "30"))
                .andExpect(status().isOk());

        verify(itemHistoryService).getHistory(42, 30, "jita");
    }

    @Test
    void getItemHistory_returns200WithEmptyList_whenTypeIdHasNoHistory() throws Exception {
        when(itemHistoryService.getHistory(999, 7, "jita")).thenReturn(List.of());

        mockMvc.perform(get("/market/items/999/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void getItemHistory_returns400_whenDaysIsZero() throws Exception {
        mockMvc.perform(get("/market/items/42/history").param("days", "0"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(itemHistoryService);
    }

    @Test
    void getItemHistory_returns400_whenDaysIsNegative() throws Exception {
        mockMvc.perform(get("/market/items/42/history").param("days", "-1"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(itemHistoryService);
    }

    @Test
    void getItemHistory_usesExplicitHubParam_insteadOfTheJitaDefault() throws Exception {
        when(itemHistoryService.getHistory(42, 7, "dodixie")).thenReturn(List.of());

        mockMvc.perform(get("/market/items/42/history").param("hub", "dodixie"))
                .andExpect(status().isOk());

        verify(itemHistoryService).getHistory(42, 7, "dodixie");
    }

    @Test
    void getItemHistory_returns400WithErrorMessageInBody_whenServiceThrowsUnknownHubException() throws Exception {
        com.eve.eve.config.EsiProperties properties = new com.eve.eve.config.EsiProperties();
        when(itemHistoryService.getHistory(42, 7, "notarealhub"))
                .thenThrow(new com.eve.eve.services.UnknownHubException("notarealhub", properties.getHubs()));

        mockMvc.perform(get("/market/items/42/history").param("hub", "notarealhub"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("notarealhub")));
    }
}
