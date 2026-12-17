package com.eve.eve.controllers;

import com.eve.eve.models.dto.ItemProfitsPageDto;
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

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Verifies the bare @CrossOrigin on MarketController (allow-all-origins, no args) actually
// produces the Access-Control-Allow-Origin response header the React frontend needs for its
// cross-origin fetches to succeed in a real browser (eve-004) - this is a verification test for
// pre-existing config, not a new CORS policy; see the eve-004 card for why no new CORS
// configuration class was added here.
@WebMvcTest(MarketController.class)
class MarketControllerCorsTest {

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
    void getProfits_includesAccessControlAllowOriginHeader_whenRequestCarriesOrigin() throws Exception {
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita"))
                .thenReturn(new ItemProfitsPageDto(List.of(), 0, 20, 0));

        mockMvc.perform(get("/market/profits").header("Origin", "http://example.com"))
                .andExpect(status().isOk())
                // Bare @CrossOrigin (no args) configures allowedOrigins="*", so Spring returns
                // the literal wildcard here rather than echoing the request's Origin back -
                // confirmed by this test actually failing against "http://example.com" first
                // (RED), with the real header value "*" visible in that failure's diff.
                .andExpect(header().string("Access-Control-Allow-Origin", "*"));
    }

    @Test
    void preflightRequest_isAllowed_withAccessControlAllowOriginHeader() throws Exception {
        mockMvc.perform(options("/market/profits")
                        .header("Origin", "http://example.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "*"));
    }
}
