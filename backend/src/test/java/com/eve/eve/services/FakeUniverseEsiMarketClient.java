package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hand-written test double for EsiMarketClient, scoped to ItemMasterSeederTest's two calls only
 * (getUniverseTypeIds, getItemDetail) - mirrors FakeMarketGroupEsiMarketClient's/
 * FakeOrderBookEsiMarketClient's pattern (fakes the external ESI HTTP boundary itself, not the
 * logic under test; no mocking framework) without coupling to either of those classes' much
 * larger state.
 */
class FakeUniverseEsiMarketClient implements EsiMarketClient {

    private final Map<Integer, List<Integer>> typeIdsByPage;
    private final Set<Integer> failingTypeIds;
    private final long perCallDelayMillis;
    private final Map<Integer, AtomicInteger> detailFailuresRemainingByTypeId = new ConcurrentHashMap<>();
    private final Map<Integer, EsiClientException> detailRetryableFailureByTypeId = new ConcurrentHashMap<>();
    // Mirrors FakeEsiMarketClient#historyCallCountByTypeId/historyCallCount: lets a test prove a
    // retry actually happened (attempt count > 1), not just that the type_id ended up saved,
    // which an always-succeeding fake would also produce.
    private final Map<Integer, AtomicInteger> detailCallCountByTypeId = new ConcurrentHashMap<>();
    private final AtomicInteger universePageCalls = new AtomicInteger(0);

    FakeUniverseEsiMarketClient(Map<Integer, List<Integer>> typeIdsByPage, Set<Integer> failingTypeIds) {
        this(typeIdsByPage, failingTypeIds, 0);
    }

    FakeUniverseEsiMarketClient(Map<Integer, List<Integer>> typeIdsByPage, Set<Integer> failingTypeIds,
                                 long perCallDelayMillis) {
        this.typeIdsByPage = typeIdsByPage;
        this.failingTypeIds = failingTypeIds;
        this.perCallDelayMillis = perCallDelayMillis;
    }

    /** Mirrors FakeEsiMarketClient#withHistoryFailuresThenSuccess: typeId's getItemDetail()
     * throws exceptionPerFailure exactly failTimes times, then falls through to the normal
     * success path (proving EsiCallRetrier recovers it instead of permanently failing it). */
    void withDetailFailuresThenSuccess(int typeId, int failTimes, EsiClientException exceptionPerFailure) {
        detailFailuresRemainingByTypeId.put(typeId, new AtomicInteger(failTimes));
        detailRetryableFailureByTypeId.put(typeId, exceptionPerFailure);
    }

    int detailCallCount(int typeId) {
        return detailCallCountByTypeId.getOrDefault(typeId, new AtomicInteger(0)).get();
    }

    // eve-034 sync speedup: X-Pages is the highest configured page (ItemMasterSeeder now reads
    // the page count from it instead of esi.universe.page-end).
    @Override
    public EsiResponse<List<UniverseName>> getNames(List<Long> ids) {
        throw new UnsupportedOperationException("not used by FakeUniverseEsiMarketClient's tests");
    }

    @Override
    public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
        sleepSilently();
        universePageCalls.incrementAndGet();
        int pageCount = typeIdsByPage.keySet().stream().mapToInt(Integer::intValue).max().orElse(1);
        return new EsiResponse<>(typeIdsByPage.getOrDefault(page, List.of()), null, null, pageCount);
    }

    int universePageCalls() {
        return universePageCalls.get();
    }

    @Override
    public EsiResponse<ItemDetail> getItemDetail(int typeId) {
        sleepSilently();
        detailCallCountByTypeId.computeIfAbsent(typeId, k -> new AtomicInteger(0)).incrementAndGet();
        AtomicInteger remaining = detailFailuresRemainingByTypeId.get(typeId);
        if (remaining != null && remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw detailRetryableFailureByTypeId.get(typeId);
        }
        if (failingTypeIds.contains(typeId)) {
            throw new EsiClientException("simulated permanent ESI failure for type_id " + typeId, new RuntimeException());
        }
        // eve-043: packaged_volume = typeId / 100, volume = typeId * 10, so a test can tell which one was used.
        return new EsiResponse<>(new ItemDetail("Item-" + typeId, typeId, typeId + 1000, typeId / 100.0, typeId * 10.0), null);
    }

    private void sleepSilently() {
        if (perCallDelayMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(perCallDelayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page) {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }

    @Override
    public EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }

    @Override
    public EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }

    @Override
    public EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }

    @Override
    public EsiResponse<List<Integer>> getMarketGroupIds() {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId) {
        throw new UnsupportedOperationException("not used by ItemMasterSeederTest");
    }
}
