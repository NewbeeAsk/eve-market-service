package com.eve.eve.controllers;

import com.eve.eve.models.dto.MarketGroupNodeDto;
import com.eve.eve.services.EsiClientException;
import com.eve.eve.services.EsiRateLimitExhaustedException;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Mirrors MarketControllerItemHistoryTest's request-wiring coverage (mocked service) for the new
 * GET /market/groups endpoint.
 */
@WebMvcTest(MarketController.class)
class MarketControllerGroupsTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ManageMarketInformationService manageMarketInformationService;

    @MockBean
    private ItemHistoryService itemHistoryService;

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
    void getGroups_returnsTreeFromMarketGroupService() throws Exception {
        MarketGroupNodeDto child = new MarketGroupNodeDto(2, "Frigates", List.of(), List.of(100, 101));
        MarketGroupNodeDto root = new MarketGroupNodeDto(1, "Ships", List.of(child), List.of());
        when(marketGroupService.getGroupTree()).thenReturn(List.of(root));

        mockMvc.perform(get("/market/groups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].name").value("Ships"))
                .andExpect(jsonPath("$[0].children[0].id").value(2))
                .andExpect(jsonPath("$[0].children[0].name").value("Frigates"))
                .andExpect(jsonPath("$[0].children[0].typeIds[0]").value(100))
                .andExpect(jsonPath("$[0].children[0].typeIds[1]").value(101));

        verify(marketGroupService).getGroupTree();
    }

    // HIGH-3(c) code-review fix (2026-11-23): without a scoped @ExceptionHandler, an
    // EsiClientException escaping MarketGroupService used to reach the client as Spring's
    // default bodyless 500, with no indication anything ESI-related failed. Mapped to 502
    // (Bad Gateway: this server failed because an upstream dependency - ESI - failed), with a
    // message body like every other error this controller already maps (InvalidProfitQueryException).
    @Test
    void getGroups_returns502WithMessage_whenMarketGroupServiceThrowsEsiClientException() throws Exception {
        when(marketGroupService.getGroupTree())
                .thenThrow(new EsiClientException("simulated ESI failure", new RuntimeException()));

        mockMvc.perform(get("/market/groups"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Upstream ESI request failed: simulated ESI failure"));
    }

    // Nit fix (2026-11-23): the handler's message was hardcoded to this one route ("Failed to
    // fetch market group data from ESI") even though it's controller-wide - generalized to apply
    // cleanly to any future route's ESI call too.
    //
    // Also-noted fix (2026-11-23): if rateLimiter.awaitErrorBudget() itself throws
    // EsiRateLimitExhaustedException (not an EsiClientException), it used to fall through
    // uncaught to Spring's bare bodyless 500 instead of the same clean 502 every other ESI
    // failure gets - mapped here too, since it's the same "an upstream ESI dependency failed"
    // situation from the client's point of view.
    @Test
    void getGroups_returns502WithMessage_whenMarketGroupServiceThrowsEsiRateLimitExhaustedException() throws Exception {
        when(marketGroupService.getGroupTree())
                .thenThrow(new EsiRateLimitExhaustedException("simulated rate limit exhaustion"));

        mockMvc.perform(get("/market/groups"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Upstream ESI request failed: simulated rate limit exhaustion"));
    }
}
