package com.eve.eve.controllers;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.SyncStatusDto;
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

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MarketController.class)
class MarketControllerSyncTest {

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

    // eve-041: manual sync disabled (POST /market/sync and GET /market/items commented out in
    // MarketController) - these tests are kept commented out to restore together with them.
    /*
    @Test
    void postSync_returns202AndStarted_whenServiceStartsSync() throws Exception {
        when(manageMarketInformationService.TryStartSync("jita", SyncTriggerType.MANUAL)).thenReturn(true);

        mockMvc.perform(post("/market/sync"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("started"));

        verify(manageMarketInformationService).TryStartSync("jita", SyncTriggerType.MANUAL);
    }

    @Test
    void postSync_returns409AndAlreadyRunning_whenServiceRejectsStart() throws Exception {
        when(manageMarketInformationService.TryStartSync("jita", SyncTriggerType.MANUAL)).thenReturn(false);

        mockMvc.perform(post("/market/sync"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("already_running"));

        verify(manageMarketInformationService).TryStartSync("jita", SyncTriggerType.MANUAL);
    }

    @Test
    void getItems_returns202AndStarted_whenServiceStartsSync() throws Exception {
        when(manageMarketInformationService.TryStartSync("jita", SyncTriggerType.MANUAL)).thenReturn(true);

        mockMvc.perform(get("/market/items"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("started"));

        verify(manageMarketInformationService).TryStartSync("jita", SyncTriggerType.MANUAL);
        verify(manageMarketInformationService, never()).GetItemIdList(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void getItems_returns409AndAlreadyRunning_whenServiceRejectsStart() throws Exception {
        when(manageMarketInformationService.TryStartSync("jita", SyncTriggerType.MANUAL)).thenReturn(false);

        mockMvc.perform(get("/market/items"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("already_running"));

        verify(manageMarketInformationService).TryStartSync("jita", SyncTriggerType.MANUAL);
        verify(manageMarketInformationService, never()).GetItemIdList(org.mockito.ArgumentMatchers.any());
    }
    */

    @Test
    void getSyncStatus_returnsServiceStatus_whenSyncIsRunning() throws Exception {
        when(manageMarketInformationService.GetSyncStatus()).thenReturn(new SyncStatusDto(true, null));

        mockMvc.perform(get("/market/sync/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(true))
                .andExpect(jsonPath("$.lastCompletedAt").doesNotExist());
    }

    @Test
    void getSyncStatus_returnsServiceStatus_whenSyncIsNotRunning() throws Exception {
        when(manageMarketInformationService.GetSyncStatus())
                .thenReturn(new SyncStatusDto(false, "2026-11-18T10:00:00Z"));

        mockMvc.perform(get("/market/sync/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(false))
                .andExpect(jsonPath("$.lastCompletedAt").value("2026-11-18T10:00:00Z"));
    }

    // eve-041: manual sync disabled (POST /market/sync commented out) - kept to restore with it.
    /*
    @Test
    void postSync_threadsTheGivenHubQueryParam_toTheService() throws Exception {
        when(manageMarketInformationService.TryStartSync("rens", SyncTriggerType.MANUAL)).thenReturn(true);

        mockMvc.perform(post("/market/sync").param("hub", "rens"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("started"));

        verify(manageMarketInformationService).TryStartSync("rens", SyncTriggerType.MANUAL);
    }

    @Test
    void postSync_returns400WithErrorMessageInBody_whenServiceThrowsUnknownHubException() throws Exception {
        EsiProperties properties = new EsiProperties();
        when(manageMarketInformationService.TryStartSync("notarealhub", SyncTriggerType.MANUAL))
                .thenThrow(new UnknownHubException("notarealhub", properties.getHubs()));

        mockMvc.perform(post("/market/sync").param("hub", "notarealhub"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("notarealhub")));
    }
    */

    @Test
    void postSync_andGetItems_noLongerStartASync_becauseManualSyncIsDisabled() throws Exception {
        // eve-041: syncs run only on the schedule; neither former trigger endpoint may start one.
        mockMvc.perform(post("/market/sync")).andExpect(status().is4xxClientError());
        mockMvc.perform(post("/market/sync").param("hub", "rens")).andExpect(status().is4xxClientError());
        mockMvc.perform(get("/market/items")).andExpect(status().is4xxClientError());

        verify(manageMarketInformationService, never()).TryStartSync(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }
}
