package com.eve.eve.controllers;

import com.eve.eve.models.dto.HubDto;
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
 * Mirrors MarketControllerGroupsTest's request-wiring coverage (mocked service) for the new
 * GET /market/hubs endpoint (eve-034 increment 2).
 */
@WebMvcTest(MarketController.class)
class MarketControllerHubsTest {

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
    void getHubs_returnsConfiguredHubs_inConfiguredOrder_withOnlySlugAndDisplayName() throws Exception {
        List<HubDto> hubs = List.of(
                new HubDto("jita", "Jita"),
                new HubDto("amarr", "Amarr"),
                new HubDto("dodixie", "Dodixie"),
                new HubDto("rens", "Rens"),
                new HubDto("hek", "Hek"));
        when(manageMarketInformationService.GetHubs()).thenReturn(hubs);

        mockMvc.perform(get("/market/hubs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].slug").value("jita"))
                .andExpect(jsonPath("$[0].displayName").value("Jita"))
                .andExpect(jsonPath("$[1].slug").value("amarr"))
                .andExpect(jsonPath("$[1].displayName").value("Amarr"))
                .andExpect(jsonPath("$[2].slug").value("dodixie"))
                .andExpect(jsonPath("$[3].slug").value("rens"))
                .andExpect(jsonPath("$[4].slug").value("hek"))
                .andExpect(jsonPath("$[0].stationId").doesNotExist())
                .andExpect(jsonPath("$[0].regionId").doesNotExist());

        verify(manageMarketInformationService).GetHubs();
    }
}
