package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;

import com.eve.eve.models.UniverseName;

import java.util.List;

/**
 * Raw ESI HTTP calls needed by the item-pull path, extracted out of
 * ManageMarketInformationService so each call takes its parameters and returns its result by
 * value - no shared mutable request/response fields - making it safe to call concurrently from
 * multiple threads. GetRegionsList()'s region-detail calls are explicitly out of scope and
 * remain inline in ManageMarketInformationService.
 */
public interface EsiMarketClient {
    // eve-034 sync speedup: one page of the whole region's order book (both sides, all type_ids),
    // with the total page count in EsiResponse.pages() (X-Pages). Replaces the old per-region
    // market-types list + per-type_id buy/sell calls in the recurring sync.
    EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page);

    EsiResponse<ItemDetail> getItemDetail(int typeId);

    EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId);

    EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId);

    EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId);

    // eve-022: backs the market category/group tree endpoint. ESI gives no single "tree"
    // response - getMarketGroupIds() returns the flat list of every market_group_id, and
    // getMarketGroup() fetches one group's own detail (name/description/type_ids/parent); the
    // caller (MarketGroupService) reconstructs the tree by walking parent_group_id links.
    EsiResponse<List<Integer>> getMarketGroupIds();

    EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId);

    // eve-035: the same group with an explicit ESI language variant ("en", "en-us") or none
    // (null). ESI caches each variant separately and some cached entries have an empty name, so
    // MarketGroupService re-asks an unnamed group in another variant. Test doubles that don't
    // care about language inherit this default.
    default EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId, String language) {
        return getMarketGroup(marketGroupId);
    }

    // eve-031 Task 4: backs the one-time ItemMasterSeeder - ESI's FULL universe/types list (ALL
    // type_ids, published or not), distinct from the market order book above. Page count comes from
    // EsiResponse.pages() (X-Pages), not from configuration.
    EsiResponse<List<Integer>> getUniverseTypeIds(int page);

    // eve-035: POST /universe/names/ - resolves up to 1000 ids (stations, solar systems, types)
    // to English names in one call. ESI rejects the whole batch with 400 if any id is not a
    // valid int32, so player-structure ids (64-bit) must never be passed here.
    EsiResponse<List<UniverseName>> getNames(List<Long> ids);
}
