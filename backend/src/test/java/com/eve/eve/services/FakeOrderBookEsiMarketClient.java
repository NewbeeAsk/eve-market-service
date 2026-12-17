package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Hand-written test double for EsiMarketClient, scoped to the per-item read endpoints
 * (ItemOrderBookServiceTest, LocationNameServiceTest, MarketHistoryServiceTest) - mirrors
 * FakeMarketGroupEsiMarketClient's/FakeEsiMarketClient's pattern (fakes the external ESI HTTP
 * boundary itself, not the logic under test; no mocking framework).
 *
 * getNames answers every id it is asked about: from the names given to withName(), else a
 * generated "Name <id>" with category "station" - so tests that don't care about names still get
 * a deterministic answer. failNames() makes getNames throw, like an ESI outage.
 */
class FakeOrderBookEsiMarketClient implements EsiMarketClient {

    private final List<OrderDetail> buyOrders;
    private final List<OrderDetail> sellOrders;
    private final Map<Long, UniverseName> namesById = new HashMap<>();
    private final List<List<Long>> namesCalls = new ArrayList<>();
    private List<HistoryDetail> history = List.of();
    private boolean failNames;
    private int regionIdSeenByGetBuyOrders;
    private int typeIdSeenByGetBuyOrders;
    private int regionIdSeenByGetSellOrders;
    private int typeIdSeenByGetSellOrders;
    private int regionIdSeenByGetHistory;
    private int typeIdSeenByGetHistory;

    FakeOrderBookEsiMarketClient(List<OrderDetail> buyOrders, List<OrderDetail> sellOrders) {
        this.buyOrders = buyOrders;
        this.sellOrders = sellOrders;
    }

    FakeOrderBookEsiMarketClient withName(long id, String name, String category) {
        namesById.put(id, new UniverseName(id, name, category));
        return this;
    }

    FakeOrderBookEsiMarketClient withHistory(List<HistoryDetail> history) {
        this.history = history;
        return this;
    }

    FakeOrderBookEsiMarketClient failNames() {
        this.failNames = true;
        return this;
    }

    List<List<Long>> namesCalls() {
        return namesCalls;
    }

    int regionIdSeenByGetBuyOrders() {
        return regionIdSeenByGetBuyOrders;
    }

    int typeIdSeenByGetBuyOrders() {
        return typeIdSeenByGetBuyOrders;
    }

    int regionIdSeenByGetSellOrders() {
        return regionIdSeenByGetSellOrders;
    }

    int typeIdSeenByGetSellOrders() {
        return typeIdSeenByGetSellOrders;
    }

    int regionIdSeenByGetHistory() {
        return regionIdSeenByGetHistory;
    }

    int typeIdSeenByGetHistory() {
        return typeIdSeenByGetHistory;
    }

    @Override
    public EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId) {
        this.regionIdSeenByGetBuyOrders = regionId;
        this.typeIdSeenByGetBuyOrders = typeId;
        return new EsiResponse<>(buyOrders, null);
    }

    @Override
    public EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId) {
        this.regionIdSeenByGetSellOrders = regionId;
        this.typeIdSeenByGetSellOrders = typeId;
        return new EsiResponse<>(sellOrders, null);
    }

    @Override
    public EsiResponse<List<UniverseName>> getNames(List<Long> ids) {
        namesCalls.add(List.copyOf(ids));
        if (failNames) {
            throw new EsiClientException("simulated /universe/names/ failure", null, 503, null, null);
        }
        List<UniverseName> result = new ArrayList<>();
        for (Long id : ids) {
            result.add(namesById.getOrDefault(id, new UniverseName(id, "Name " + id, "station")));
        }
        return new EsiResponse<>(result, null);
    }

    @Override
    public EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId) {
        this.regionIdSeenByGetHistory = regionId;
        this.typeIdSeenByGetHistory = typeId;
        return new EsiResponse<>(history, null);
    }

    @Override
    public EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page) {
        throw new UnsupportedOperationException("not used by the per-item endpoint tests");
    }

    @Override
    public EsiResponse<ItemDetail> getItemDetail(int typeId) {
        throw new UnsupportedOperationException("not used by the per-item endpoint tests");
    }

    @Override
    public EsiResponse<List<Integer>> getMarketGroupIds() {
        throw new UnsupportedOperationException("not used by the per-item endpoint tests");
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId) {
        throw new UnsupportedOperationException("not used by the per-item endpoint tests");
    }

    @Override
    public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
        throw new UnsupportedOperationException("not used by the per-item endpoint tests");
    }
}
