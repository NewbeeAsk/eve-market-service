package com.eve.eve.controllers;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.dto.MarketHistoryPointDto;
import com.eve.eve.models.dto.OrderBookDto;
import com.eve.eve.models.dto.OrderBookEntryDto;
import com.eve.eve.services.EsiClientException;
import com.eve.eve.services.ItemHistoryService;
import com.eve.eve.services.ItemOrderBookService;
import com.eve.eve.services.MarketHistoryService;
import com.eve.eve.services.ManageMarketInformationService;
import com.eve.eve.services.MarketGroupService;
import com.eve.eve.services.UnknownHubException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Mirrors MarketControllerItemHistoryTest's/MarketControllerGroupsTest's request-wiring coverage
 * (mocked service) for the new GET /market/items/{type_id}/orders endpoint (eve-023).
 */
@WebMvcTest(MarketController.class)
class MarketControllerItemOrderBookTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ManageMarketInformationService manageMarketInformationService;

    @MockBean
    private ItemHistoryService itemHistoryService;

    @MockBean
    private MarketGroupService marketGroupService;

    @MockBean
    private ItemOrderBookService itemOrderBookService;

    // eve-035's GET /market/items/{type_id}/market-history endpoint - mocked only so @WebMvcTest
    // can construct the controller bean.
    @MockBean
    private MarketHistoryService marketHistoryService;

    @Test
    void getOrders_returnsOrderBookFromService() throws Exception {
        OrderBookEntryDto buyEntry = new OrderBookEntryDto(30.0, 5, 1, "region", "60003760",
                "2026-11-20T10:00:00Z", 90);
        OrderBookEntryDto sellEntry = new OrderBookEntryDto(45.0, 3, 1, "region", "60003761",
                "2026-11-20T11:00:00Z", 90);
        when(itemOrderBookService.getOrderBook(42, "jita"))
                .thenReturn(new OrderBookDto(List.of(buyEntry), List.of(sellEntry)));

        mockMvc.perform(get("/market/items/42/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.buyOrders[0].price").value(30.0))
                .andExpect(jsonPath("$.buyOrders[0].volumeRemain").value(5))
                .andExpect(jsonPath("$.buyOrders[0].minVolume").value(1))
                .andExpect(jsonPath("$.buyOrders[0].range").value("region"))
                .andExpect(jsonPath("$.buyOrders[0].locationId").value("60003760"))
                .andExpect(jsonPath("$.buyOrders[0].issued").value("2026-11-20T10:00:00Z"))
                .andExpect(jsonPath("$.buyOrders[0].duration").value(90))
                .andExpect(jsonPath("$.sellOrders[0].price").value(45.0));

        verify(itemOrderBookService).getOrderBook(42, "jita");
    }

    @Test
    void getOrders_passesTheHubParam_andAnUnknownHubIs400() throws Exception {
        when(itemOrderBookService.getOrderBook(42, "amarr")).thenReturn(new OrderBookDto(List.of(), List.of()));
        when(itemOrderBookService.getOrderBook(42, "nowhere")).thenThrow(new UnknownHubException("nowhere", new EsiProperties().getHubs()));

        mockMvc.perform(get("/market/items/42/orders?hub=amarr")).andExpect(status().isOk());
        mockMvc.perform(get("/market/items/42/orders?hub=nowhere")).andExpect(status().isBadRequest());

        verify(itemOrderBookService).getOrderBook(42, "amarr");
    }

    @Test
    void getMarketHistory_returnsTheServicesPoints_forTheHubAndDays() throws Exception {
        when(marketHistoryService.getHistory(34, "amarr", 30)).thenReturn(List.of(
                new MarketHistoryPointDto("2026-12-15", 3.76, 3.87, 3.61, 6203771528.0, 2284)));

        mockMvc.perform(get("/market/items/34/market-history?hub=amarr&days=30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].date").value("2026-12-15"))
                .andExpect(jsonPath("$[0].average").value(3.76))
                .andExpect(jsonPath("$[0].orderCount").value(2284));
    }

    @Test
    void getMarketHistory_defaultsToJitaAnd365Days_andRejectsDaysBelowOne() throws Exception {
        when(marketHistoryService.getHistory(34, "jita", 365)).thenReturn(List.of());

        mockMvc.perform(get("/market/items/34/market-history")).andExpect(status().isOk());
        mockMvc.perform(get("/market/items/34/market-history?days=0")).andExpect(status().isBadRequest());

        verify(marketHistoryService).getHistory(34, "jita", 365);
    }

    @Test
    void getOrders_returns200WithEmptyLists_whenServiceReturnsEmptyOrderBook() throws Exception {
        when(itemOrderBookService.getOrderBook(999999, "jita")).thenReturn(new OrderBookDto(List.of(), List.of()));

        mockMvc.perform(get("/market/items/999999/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.buyOrders").isEmpty())
                .andExpect(jsonPath("$.sellOrders").isEmpty());
    }

    @Test
    void getOrders_returns502WithMessage_whenServiceThrowsEsiClientException() throws Exception {
        when(itemOrderBookService.getOrderBook(42, "jita"))
                .thenThrow(new EsiClientException("simulated ESI failure", new RuntimeException()));

        mockMvc.perform(get("/market/items/42/orders"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Upstream ESI request failed: simulated ESI failure"));
    }
}
