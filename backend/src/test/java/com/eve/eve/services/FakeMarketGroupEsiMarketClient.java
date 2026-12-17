package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hand-written test double for EsiMarketClient, scoped to MarketGroupServiceTest's two group
 * calls only - mirrors FakeEsiMarketClient's pattern (fakes the external ESI HTTP boundary
 * itself, not the logic under test; no mocking framework) without coupling to that class's much
 * larger sync-runner-specific state. Tracks call counts so tests can prove MarketGroupService's
 * 24h cache is actually reused instead of re-fetching every call.
 *
 * Code-review follow-up (2026-11-23, eve-022 HIGH-1/HIGH-3 fixes): gained two more capabilities,
 * mirroring FakeEsiMarketClient's existing idioms rather than inventing new ones -
 * (a) optional start/proceed latches on getMarketGroupIds(), letting a test deterministically
 * prove MarketGroupService.getGroupTree() is single-flight on a cold cache by blocking the first
 * build mid-flight and observing whether a concurrent second caller started its own build; and
 * (b) withGroupDetailFailuresThenSuccess(), mirroring FakeEsiMarketClient's
 * withDetailFailuresThenSuccess(), letting a test prove a transient getMarketGroup() failure is
 * retried rather than discarding the whole tree build.
 *
 * Code-review follow-up (2026-11-23, eve-022 mutation-testing gap): gained two more capabilities,
 * again mirroring FakeEsiMarketClient's existing idioms -
 * (c) withGroupDetailRateLimitHeaders(), letting a success response for one groupId carry
 * arbitrary EsiRateLimitHeaders (e.g. a low remain), so a test can prove the NEXT group's
 * fetchGroupDetail() call genuinely observes and waits on that recorded error budget; and
 * (d) groupDetailCallTimestampsNanos(), a single call-order-wide list of nanoTime readings taken
 * at the start of every getMarketGroup() invocation (unlike FakeEsiMarketClient's per-typeId
 * timestamp map, this class only ever calls each groupId once per build, so one shared,
 * call-ordered list is enough to measure the gap between two different groups' calls - mirroring
 * MarketItemSyncRunnerTest's detailCallTimestampsNanos() idiom for isolating ONE specific wait
 * from any other, unrelated wait elsewhere in the same call chain).
 * (e) withGroupIdsFailuresThenSuccess(), mirroring (b) above but for the single
 * getMarketGroupIds() call, letting a test prove a transient failure on THAT call is retried too.
 */
class FakeMarketGroupEsiMarketClient implements EsiMarketClient {

    private final List<Integer> groupIds;
    private final Map<Integer, MarketGroupDetail> groupsById;
    private final AtomicInteger groupIdsCallCount = new AtomicInteger(0);
    private final AtomicInteger groupDetailCallCount = new AtomicInteger(0);
    private final CountDownLatch groupIdsCallStartedLatch;
    private final CountDownLatch groupIdsCallProceedLatch;
    private final Map<Integer, AtomicInteger> detailFailuresRemainingByGroupId = new ConcurrentHashMap<>();
    private final Map<Integer, EsiClientException> detailRetryableFailureByGroupId = new ConcurrentHashMap<>();
    private final Map<Integer, EsiRateLimitHeaders> detailRateLimitHeadersByGroupId = new ConcurrentHashMap<>();
    private final List<Long> groupDetailCallTimestampsNanos = new CopyOnWriteArrayList<>();
    private final AtomicInteger groupIdsFailuresRemaining = new AtomicInteger(0);
    private EsiClientException groupIdsRetryableFailure;
    // eve-035: how many more times getMarketGroup(id) answers that group with an EMPTY name,
    // like the real ESI intermittently does.
    private final Map<Integer, AtomicInteger> unnamedAnswersRemainingByGroupId = new ConcurrentHashMap<>();

    private final List<String> refetchLanguages = new CopyOnWriteArrayList<>();

    List<String> refetchLanguages() {
        return refetchLanguages;
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId, String language) {
        refetchLanguages.add(String.valueOf(language));
        return getMarketGroup(marketGroupId);
    }

    FakeMarketGroupEsiMarketClient answerUnnamed(int groupId, int times) {
        unnamedAnswersRemainingByGroupId.put(groupId, new AtomicInteger(times));
        return this;
    }

    FakeMarketGroupEsiMarketClient(List<Integer> groupIds, Map<Integer, MarketGroupDetail> groupsById) {
        this(groupIds, groupsById, null, null);
    }

    // Used only by the HIGH-1 single-flight proof: groupIdsCallStartedLatch is counted down the
    // instant getMarketGroupIds() is entered (so the test knows the first build has truly
    // started), and the call then blocks on groupIdsCallProceedLatch until the test releases it -
    // simulating a slow in-flight build for a second concurrent caller to race against.
    FakeMarketGroupEsiMarketClient(List<Integer> groupIds, Map<Integer, MarketGroupDetail> groupsById,
                                    CountDownLatch groupIdsCallStartedLatch, CountDownLatch groupIdsCallProceedLatch) {
        this.groupIds = groupIds;
        this.groupsById = groupsById;
        this.groupIdsCallStartedLatch = groupIdsCallStartedLatch;
        this.groupIdsCallProceedLatch = groupIdsCallProceedLatch;
    }

    int groupIdsCallCount() {
        return groupIdsCallCount.get();
    }

    int groupDetailCallCount() {
        return groupDetailCallCount.get();
    }

    /** Mirrors FakeEsiMarketClient#withDetailFailuresThenSuccess: groupId's getMarketGroup()
     * throws exceptionPerFailure exactly failTimes times, then falls through to the normal
     * success path (proving EsiCallRetrier recovers it instead of discarding the whole build). */
    void withGroupDetailFailuresThenSuccess(int groupId, int failTimes, EsiClientException exceptionPerFailure) {
        detailFailuresRemainingByGroupId.put(groupId, new AtomicInteger(failTimes));
        detailRetryableFailureByGroupId.put(groupId, exceptionPerFailure);
    }

    /** groupId's getMarketGroup() success response carries the given rate-limit headers, letting
     * a test prove the NEXT group's fetchGroupDetail() call observes and reacts to them. */
    void withGroupDetailRateLimitHeaders(int groupId, EsiRateLimitHeaders headers) {
        detailRateLimitHeadersByGroupId.put(groupId, headers);
    }

    /** getMarketGroupIds() throws exceptionPerFailure exactly failTimes times, then falls through
     * to the normal success path - mirrors withGroupDetailFailuresThenSuccess for the one call
     * that previously had no retry coverage at all. */
    void withGroupIdsFailuresThenSuccess(int failTimes, EsiClientException exceptionPerFailure) {
        groupIdsFailuresRemaining.set(failTimes);
        groupIdsRetryableFailure = exceptionPerFailure;
    }

    /** nanoTime readings taken at the start of every getMarketGroup() call, in call order - lets
     * a test measure the gap between two different groups' calls, isolated from any other,
     * unrelated wait in the same build (same idiom as FakeEsiMarketClient's
     * detailCallTimestampsNanos()). */
    List<Long> groupDetailCallTimestampsNanos() {
        return groupDetailCallTimestampsNanos;
    }

    @Override
    public EsiResponse<List<Integer>> getMarketGroupIds() {
        groupIdsCallCount.incrementAndGet();
        if (groupIdsCallStartedLatch != null) {
            groupIdsCallStartedLatch.countDown();
        }
        if (groupIdsCallProceedLatch != null) {
            try {
                boolean released = groupIdsCallProceedLatch.await(5, TimeUnit.SECONDS);
                if (!released) {
                    throw new IllegalStateException("groupIdsCallProceedLatch was never released within 5s");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Interrupted while blocked on groupIdsCallProceedLatch", e);
            }
        }
        if (groupIdsFailuresRemaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw groupIdsRetryableFailure;
        }
        return new EsiResponse<>(groupIds, null);
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId) {
        groupDetailCallCount.incrementAndGet();
        groupDetailCallTimestampsNanos.add(System.nanoTime());
        AtomicInteger remaining = detailFailuresRemainingByGroupId.get(marketGroupId);
        if (remaining != null && remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw detailRetryableFailureByGroupId.get(marketGroupId);
        }
        MarketGroupDetail detail = groupsById.get(marketGroupId);
        AtomicInteger unnamed = unnamedAnswersRemainingByGroupId.get(marketGroupId);
        if (unnamed != null && unnamed.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            detail = new MarketGroupDetail(detail.getMarketGroupId(), "", detail.getDescription(),
                    detail.getParentGroupId(), detail.getTypeIds());
        }
        return new EsiResponse<>(detail, detailRateLimitHeadersByGroupId.get(marketGroupId));
    }

    @Override
    public EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }

    @Override
    public EsiResponse<ItemDetail> getItemDetail(int typeId) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }

    @Override
    public EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }

    @Override
    public EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }

    @Override
    public EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }

    @Override
    public EsiResponse<List<UniverseName>> getNames(List<Long> ids) {
        throw new UnsupportedOperationException("not used by FakeMarketGroupEsiMarketClient's tests");
    }

    @Override
    public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
        throw new UnsupportedOperationException("not used by MarketGroupServiceTest");
    }
}
