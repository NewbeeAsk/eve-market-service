package com.eve.eve.controllers;

import com.eve.eve.models.dto.ItemProfitDto;
import com.eve.eve.models.dto.ItemProfitsPageDto;
import com.eve.eve.services.InvalidProfitQueryException;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MarketController.class)
class MarketControllerProfitsTest {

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
    void getProfits_usesDefaultPageAndSize_whenNoParamsGiven() throws Exception {
        ItemProfitDto dto = new ItemProfitDto(587, "Rifter", 100.0, 150.0, 50.0, 1500.0);
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(dto), 0, 20, 1);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].typeId").value(587))
                .andExpect(jsonPath("$.content[0].name").value("Rifter"))
                .andExpect(jsonPath("$.content[0].buyPrice").value(100.0))
                .andExpect(jsonPath("$.content[0].sellPrice").value(150.0))
                .andExpect(jsonPath("$.content[0].spreadPercent").value(50.0))
                .andExpect(jsonPath("$.content[0].dailyCashFlow").value(1500.0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1));

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_passesExplicitPageAndSize_whenParamsGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 2, 10, 0);
        when(manageMarketInformationService.GetItemProfits(2, 10, null, null, null,
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("page", "2").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(10));

        verify(manageMarketInformationService).GetItemProfits(2, 10, null, null, null,
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_capsSizeAt100_whenRequestedSizeExceedsMax() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 100, 0);
        when(manageMarketInformationService.GetItemProfits(0, 100, null, null, null,
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("size", "500"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 100, null, null, null,
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_returns400_whenPageIsNegative() throws Exception {
        mockMvc.perform(get("/market/profits").param("page", "-1"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(manageMarketInformationService);
    }

    @Test
    void getProfits_returns400_whenSizeIsZero() throws Exception {
        mockMvc.perform(get("/market/profits").param("size", "0"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(manageMarketInformationService);
    }

    @Test
    void getProfits_forwardsQSortAndOrder_whenAllParamsGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, "rifter", "spreadPercent", "desc",
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits")
                        .param("q", "rifter")
                        .param("sort", "spreadPercent")
                        .param("order", "desc"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, "rifter", "spreadPercent", "desc",
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_forwardsSortWithNullOrder_whenOrderParamIsAbsent() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, "dailyCashFlow", null,
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("sort", "dailyCashFlow"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, "dailyCashFlow", null,
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_forwardsQAlone_whenOnlyQGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, "rifter", null, null,
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("q", "rifter"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, "rifter", null, null,
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_forwardsOrderAlone_whenSortParamIsAbsent() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, "desc",
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("order", "desc"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, null, "desc",
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_capsSizeAt100_whenSortAlsoGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 100, 0);
        when(manageMarketInformationService.GetItemProfits(0, 100, null, "spreadPercent", "asc",
                null, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("size", "500").param("sort", "spreadPercent").param("order", "asc"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 100, null, "spreadPercent", "asc",
                null, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_forwardsAllRangeFilterParams_whenAllGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits")
                        .param("buyPriceMin", "10.0")
                        .param("buyPriceMax", "20.0")
                        .param("sellPriceMin", "30.0")
                        .param("sellPriceMax", "40.0")
                        .param("spreadPercentMin", "50.0")
                        .param("spreadPercentMax", "60.0")
                        .param("cashFlowMin", "70.0")
                        .param("cashFlowMax", "80.0"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, null, null,
                10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0, "jita");
    }

    @Test
    void getProfits_forwardsOnlyBuyPriceMin_whenOnlyThatParamGiven() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                15.0, null, null, null, null, null, null, null, "jita")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("buyPriceMin", "15.0"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, null, null,
                15.0, null, null, null, null, null, null, null, "jita");
    }

    @Test
    void getProfits_returns400_whenRangeFilterParamIsNonNumeric() throws Exception {
        mockMvc.perform(get("/market/profits").param("buyPriceMin", "notANumber"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(manageMarketInformationService);
    }

    @Test
    void getProfits_returns400WithErrorMessageInBody_whenServiceThrowsInvalidProfitQueryExceptionForSort() throws Exception {
        when(manageMarketInformationService.GetItemProfits(anyInt(), anyInt(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InvalidProfitQueryException("sort must be one of [spreadPercent, dailyCashFlow]"));

        mockMvc.perform(get("/market/profits").param("sort", "notAField"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("sort must be one of [spreadPercent, dailyCashFlow]"));
    }

    @Test
    void getProfits_returns400WithErrorMessageInBody_whenServiceThrowsInvalidProfitQueryExceptionForRange() throws Exception {
        when(manageMarketInformationService.GetItemProfits(anyInt(), anyInt(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InvalidProfitQueryException("buyPriceMin must not be greater than buyPriceMax"));

        mockMvc.perform(get("/market/profits").param("buyPriceMin", "5").param("buyPriceMax", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("buyPriceMin must not be greater than buyPriceMax"));
    }

    @Test
    void getProfits_usesExplicitHubParam_insteadOfTheJitaDefault() throws Exception {
        ItemProfitsPageDto page = new ItemProfitsPageDto(List.of(), 0, 20, 0);
        when(manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "amarr")).thenReturn(page);

        mockMvc.perform(get("/market/profits").param("hub", "amarr"))
                .andExpect(status().isOk());

        verify(manageMarketInformationService).GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "amarr");
    }

    @Test
    void getProfits_returns400WithErrorMessageInBody_whenServiceThrowsUnknownHubException() throws Exception {
        com.eve.eve.config.EsiProperties properties = new com.eve.eve.config.EsiProperties();
        when(manageMarketInformationService.GetItemProfits(anyInt(), anyInt(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new com.eve.eve.services.UnknownHubException("notarealhub", properties.getHubs()));

        mockMvc.perform(get("/market/profits").param("hub", "notarealhub"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("notarealhub")));
    }
}
