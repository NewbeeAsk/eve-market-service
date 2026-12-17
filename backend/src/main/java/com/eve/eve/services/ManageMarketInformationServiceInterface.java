package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.SyncTriggerType;
import com.eve.eve.models.dto.ItemProfitsPageDto;
import com.eve.eve.models.dto.SyncRunsPageDto;
import com.eve.eve.models.dto.SyncStatusDto;

import java.util.List;

interface ManageMarketInformationServiceInterface {
    public List<Integer> GetRegionsList();
    public List<com.eve.eve.models.dto.HubDto> GetHubs();
    public List<OrderDetail> GetItemIdList(EsiProperties.Hub hub);
    public ItemProfitsPageDto GetItemProfits(int page, int size, String q, String sort, String order,
                                              Double buyPriceMin, Double buyPriceMax,
                                              Double sellPriceMin, Double sellPriceMax,
                                              Double spreadPercentMin, Double spreadPercentMax,
                                              Double cashFlowMin, Double cashFlowMax, String hub);
    // eve-034: the public, controller-facing entry point now requires a hub slug (validated
    // against EsiProperties' configured hubs; see TryStartSync's Javadoc for UnknownHubException).
    public boolean TryStartSync(String hubSlug, SyncTriggerType triggerType);
    public SyncStatusDto GetSyncStatus();
    public SyncRunsPageDto GetSyncHistory(int page, int size);
}
