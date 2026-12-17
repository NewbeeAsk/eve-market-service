package com.eve.eve.services;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.dto.MarketGroupNodeDto;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarketGroupServiceTest {

    @Test
    void getGroupTree_reconstructsNestedTree_fromFlatListOfGroupsByParentGroupId() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail child = new MarketGroupDetail(2, "Frigates", "desc", 1, List.of(100, 101));
        MarketGroupDetail grandchild = new MarketGroupDetail(3, "Rookie Frigates", "desc", 2, List.of(102));
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 2, 3),
                Map.of(1, root, 2, child, 3, grandchild));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        List<MarketGroupNodeDto> tree = service.getGroupTree();

        assertThat(tree).hasSize(1);
        MarketGroupNodeDto rootNode = tree.get(0);
        assertThat(rootNode.getId()).isEqualTo(1);
        assertThat(rootNode.getName()).isEqualTo("Ships");
        assertThat(rootNode.getChildren()).hasSize(1);
        MarketGroupNodeDto childNode = rootNode.getChildren().get(0);
        assertThat(childNode.getId()).isEqualTo(2);
        assertThat(childNode.getTypeIds()).containsExactly(100, 101);
        assertThat(childNode.getChildren()).hasSize(1);
        MarketGroupNodeDto grandchildNode = childNode.getChildren().get(0);
        assertThat(grandchildNode.getId()).isEqualTo(3);
        assertThat(grandchildNode.getTypeIds()).containsExactly(102);
        assertThat(grandchildNode.getChildren()).isEmpty();
    }

    @Test
    void getGroupTree_attachesNamedItemsSortedByName_andLeavesOutItemsWithNoMasterRow() {
        MarketGroupDetail minerals = new MarketGroupDetail(1857, "Minerals", "desc", null, List.of(35, 34, 99999));
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1857), Map.of(1857, minerals));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties(), Instant::now,
                typeIds -> Map.of(34, "Tritanium", 35, "Pyerite"));

        MarketGroupNodeDto node = service.getGroupTree().get(0);

        assertThat(node.getItems()).extracting("name").containsExactly("Pyerite", "Tritanium");
        assertThat(node.getItems()).extracting("typeId").containsExactly(35, 34);
        assertThat(node.getTypeIds()).containsExactly(35, 34, 99999);
    }

    @Test
    void getGroupTree_reFetchesAGroupThatEsiAnsweredWithAnEmptyName() {
        MarketGroupDetail ships = new MarketGroupDetail(4, "Ships", "desc", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(List.of(4), Map.of(4, ships))
                .answerUnnamed(4, 2);
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        assertThat(service.getGroupTree().get(0).getName()).isEqualTo("Ships");
        assertThat(fakeClient.groupDetailCallCount()).isEqualTo(3);
        assertThat(fakeClient.refetchLanguages()).containsExactly("en-us", "null");
    }

    @Test
    void getGroupTree_keepsAGroupUnnamed_afterTryingTheOtherLanguageVariants() {
        MarketGroupDetail unnamed = new MarketGroupDetail(2266, "", "", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(List.of(2266), Map.of(2266, unnamed));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        assertThat(service.getGroupTree().get(0).getName()).isEmpty();
        assertThat(fakeClient.groupDetailCallCount()).isEqualTo(3);
    }

    @Test
    void getGroupTree_returnsOneRootNodePerGroup_whenMultipleGroupsHaveNullParentGroupId() {
        MarketGroupDetail ships = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail modules = new MarketGroupDetail(2, "Modules", "desc", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 2),
                Map.of(1, ships, 2, modules));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        List<MarketGroupNodeDto> tree = service.getGroupTree();

        assertThat(tree).hasSize(2);
        assertThat(tree).extracting(MarketGroupNodeDto::getId).containsExactlyInAnyOrder(1, 2);
        assertThat(tree.get(0).getChildren()).isEmpty();
        assertThat(tree.get(1).getChildren()).isEmpty();
    }

    @Test
    void getGroupTree_reusesCachedTree_onSecondCallWithinTwentyFourHours() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1), Map.of(1, root));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-23T00:00:00Z"));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties(), now::get);

        service.getGroupTree();
        now.set(Instant.parse("2026-11-23T12:00:00Z")); // +12h, still within the 24h TTL
        List<MarketGroupNodeDto> secondResult = service.getGroupTree();

        assertThat(secondResult).hasSize(1);
        assertThat(fakeClient.groupIdsCallCount()).isEqualTo(1);
        assertThat(fakeClient.groupDetailCallCount()).isEqualTo(1);
    }

    @Test
    void getGroupTree_rebuildsCache_afterTwentyFourHours() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1), Map.of(1, root));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-23T00:00:00Z"));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties(), now::get);

        service.getGroupTree();
        now.set(Instant.parse("2026-11-24T00:00:01Z")); // +24h and 1s: past the TTL
        List<MarketGroupNodeDto> secondResult = service.getGroupTree();

        assertThat(secondResult).hasSize(1);
        assertThat(fakeClient.groupIdsCallCount()).isEqualTo(2);
        assertThat(fakeClient.groupDetailCallCount()).isEqualTo(2);
    }

    // HIGH-1 code-review fix (2026-11-23): proves getGroupTree() is single-flight on a cold
    // cache. The first caller's getMarketGroupIds() blocks mid-flight (via the fake client's
    // proceed latch) until released below; while it's blocked, a second concurrent caller must
    // NOT have started its own build (observed via groupIdsCallCount staying at 1) - it must
    // instead be waiting for the first build to finish and reuse its result.
    @Test
    void getGroupTree_isSingleFlight_whenTwoThreadsHitColdCacheConcurrently() throws Exception {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        CountDownLatch firstCallStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstCall = new CountDownLatch(1);
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1), Map.of(1, root), firstCallStarted, releaseFirstCall);
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<List<MarketGroupNodeDto>> firstCaller = executor.submit(service::getGroupTree);
            assertThat(firstCallStarted.await(5, TimeUnit.SECONDS))
                    .as("first caller's build must have started")
                    .isTrue();

            Future<List<MarketGroupNodeDto>> secondCaller = executor.submit(service::getGroupTree);
            // Bounded real-time proof (same convention as EsiRateLimiterTest's real-concurrency
            // proofs): while the first build is still blocked mid-flight, give a second
            // concurrent caller ample time to (wrongly) start its own build before checking.
            Thread.sleep(300);
            assertThat(fakeClient.groupIdsCallCount())
                    .as("a second concurrent caller must not start its own build while one is in flight")
                    .isEqualTo(1);

            releaseFirstCall.countDown();
            List<MarketGroupNodeDto> firstResult = firstCaller.get(5, TimeUnit.SECONDS);
            List<MarketGroupNodeDto> secondResult = secondCaller.get(5, TimeUnit.SECONDS);

            assertThat(firstResult).hasSize(1);
            assertThat(secondResult).hasSize(1);
            assertThat(fakeClient.groupIdsCallCount()).isEqualTo(1);
            assertThat(fakeClient.groupDetailCallCount()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    // HIGH-3(a) code-review fix (2026-11-23): a single transient (429) getMarketGroup() failure
    // must be retried via the existing EsiCallRetrier, not discard the whole tree build.
    @Test
    void getGroupTree_retriesTransientFailure_onGetMarketGroupCall() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail child = new MarketGroupDetail(2, "Frigates", "desc", 1, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 2), Map.of(1, root, 2, child));
        fakeClient.withGroupDetailFailuresThenSuccess(2, 1,
                new EsiClientException("simulated transient failure", null, 429,
                        new EsiRateLimitHeaders(100, 10), null));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        List<MarketGroupNodeDto> tree = service.getGroupTree();

        assertThat(tree).hasSize(1);
        assertThat(tree.get(0).getChildren()).extracting(MarketGroupNodeDto::getId).containsExactly(2);
        // 1 failed attempt + 1 successful retry for group 2, plus 1 attempt for group 1.
        assertThat(fakeClient.groupDetailCallCount()).isEqualTo(3);
    }

    // Mutation-testing follow-up (2026-11-23): the reviewer's mutation pass found that deleting
    // either rateLimiter.awaitErrorBudget() or the success-path recordRateLimitHeaders() call
    // from fetchGroupDetail() left the whole suite green - the one existing header-related test
    // (getGroupTree_retriesTransientFailure_onGetMarketGroupCall) only ever uses a comfortably
    // high remain (100), which never triggers any gating/waiting behavior. This test closes that
    // gap: group 1's success response reports an exhausted error budget (remain 0, 1s reset),
    // which the success-path recordRateLimitHeaders() call (inside fetchGroupDetail) must record
    // - and group 2's subsequent fetchGroupDetail() call's own awaitErrorBudget() must then
    // genuinely block for that ~1s reset window before calling getMarketGroup(2). Measures the
    // gap directly between the two getMarketGroup() calls' own recorded timestamps (not an
    // aggregate elapsed time), the same isolation discipline as MarketItemSyncRunnerTest's
    // eve-020 timing proofs, so this can't false-positive-pass via an unrelated wait elsewhere.
    //
    // Confirmed RED (2026-11-23) by temporarily deleting, one at a time: (a) the
    // rateLimiter.awaitErrorBudget() call inside fetchGroupDetail()'s retried lambda, and (b) the
    // success-path rateLimiter.recordRateLimitHeaders(response.rateLimitHeaders()) call - both
    // mutations left this test failing (gapMillis near 0, not >= 900) before being restored to
    // GREEN.
    @Test
    void getGroupTree_waitsOnErrorBudget_whenPriorGroupDetailResponseReportsLowRemain() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail child = new MarketGroupDetail(2, "Frigates", "desc", 1, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 2), Map.of(1, root, 2, child));
        fakeClient.withGroupDetailRateLimitHeaders(1, new EsiRateLimitHeaders(0, 1));
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        MarketGroupService service = new MarketGroupService(fakeClient, properties);

        List<MarketGroupNodeDto> tree = service.getGroupTree();

        assertThat(tree).hasSize(1);
        assertThat(tree.get(0).getChildren()).extracting(MarketGroupNodeDto::getId).containsExactly(2);
        List<Long> timestampsNanos = fakeClient.groupDetailCallTimestampsNanos();
        assertThat(timestampsNanos).hasSize(2);
        long gapMillis = TimeUnit.NANOSECONDS.toMillis(timestampsNanos.get(1) - timestampsNanos.get(0));
        assertThat(gapMillis)
                .as("group 2's fetchGroupDetail() call must have waited on the error budget group 1's response reported")
                .isGreaterThanOrEqualTo(900);
    }

    // Code-review RECOMMENDED fix (2026-11-23): the single getMarketGroupIds() call at the start
    // of buildTree() used to skip retry/logging/header-recording entirely, unlike every
    // getMarketGroup(id) call - an inconsistency that violates this project's anti-silent-failure
    // discipline for this one call site. Proves a transient (429) failure on THIS specific call
    // is retried via the same EsiCallRetrier instead of failing the whole tree build outright.
    @Test
    void getGroupTree_retriesTransientFailure_onGetMarketGroupIdsCall() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1), Map.of(1, root));
        fakeClient.withGroupIdsFailuresThenSuccess(1,
                new EsiClientException("simulated transient failure", null, 429,
                        new EsiRateLimitHeaders(100, 10), null));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        List<MarketGroupNodeDto> tree = service.getGroupTree();

        assertThat(tree).hasSize(1);
        assertThat(tree.get(0).getId()).isEqualTo(1);
        // 1 failed attempt + 1 successful retry.
        assertThat(fakeClient.groupIdsCallCount()).isEqualTo(2);
    }

    // Code-review RECOMMENDED fix (2026-11-23): a getMarketGroupIds() failure must still be
    // logged (anti-silent-failure), not vanish into a bare propagated exception. Uses HTTP 500,
    // which EsiCallRetrier never retries, so this fails on the first attempt - both
    // getMarketGroupIds() and fetchGroupDetail() share the same callWithRetryAndLogging() helper,
    // so this is the only failure-logging coverage either call site needs.
    @Test
    void getGroupTree_logsError_whenGetMarketGroupIdsFailsPermanently() {
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(List.of(), Map.of());
        EsiClientException permanentFailure = new EsiClientException("simulated permanent failure", null, 500, null, null);
        fakeClient.withGroupIdsFailuresThenSuccess(Integer.MAX_VALUE, permanentFailure);
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MarketGroupService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        Level originalLevel = logbackLogger.getLevel();
        logbackLogger.setLevel(Level.ERROR);
        try {
            assertThatThrownBy(service::getGroupTree).isSameAs(permanentFailure);

            assertThat(appender.list)
                    .filteredOn(event -> event.getLevel() == Level.ERROR
                            && event.getFormattedMessage().contains("market group id list"))
                    .isNotEmpty();
        } finally {
            logbackLogger.detachAppender(appender);
            logbackLogger.setLevel(originalLevel);
        }
    }

    // LOW-1 code-review fix (2026-11-23): callWithRetryAndLogging()'s catch blocks previously only
    // logged+rethrew EsiClientException - EsiRateLimitExhaustedException (thrown by
    // rateLimiter.awaitErrorBudget(), not an EsiClientException) passed through uncaught and
    // unlogged, breaking this method's own documented "failures are logged before propagating"
    // contract. Forces group 1's response to report an exhausted (remain 0), unknown-reset-window
    // (resetSeconds 0) error budget, then shrinks the backoff bound so group 2's subsequent
    // awaitErrorBudget() call exhausts quickly and throws - mirrors
    // getGroupTree_logsError_whenGetMarketGroupIdsFailsPermanently's structure/assertion style.
    @Test
    void getGroupTree_logsError_whenFetchGroupDetailExhaustsErrorBudget() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail child = new MarketGroupDetail(2, "Frigates", "desc", 1, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 2), Map.of(1, root, 2, child));
        fakeClient.withGroupDetailRateLimitHeaders(1, new EsiRateLimitHeaders(0, 0));
        EsiProperties properties = new EsiProperties();
        properties.getConcurrency().setErrorLimitRemainThreshold(5);
        properties.getConcurrency().setMaxBackoffIterations(1);
        properties.getConcurrency().setBackoffPauseMillis(10);
        MarketGroupService service = new MarketGroupService(fakeClient, properties);

        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MarketGroupService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        Level originalLevel = logbackLogger.getLevel();
        logbackLogger.setLevel(Level.ERROR);
        try {
            assertThatThrownBy(service::getGroupTree).isInstanceOf(EsiRateLimitExhaustedException.class);

            assertThat(appender.list)
                    .filteredOn(event -> event.getLevel() == Level.ERROR
                            && event.getFormattedMessage().contains("market_group_id 2"))
                    .isNotEmpty();
        } finally {
            logbackLogger.detachAppender(appender);
            logbackLogger.setLevel(originalLevel);
        }
    }

    // MEDIUM-4 code-review fix (2026-11-23): a group whose parentGroupId points at a nonexistent
    // id is unreachable from any root and must silently disappear only from the response, never
    // from the logs - this must log a WARN naming it, not throw (ESI data quirks shouldn't
    // hard-fail the whole endpoint).
    @Test
    void getGroupTree_logsWarn_whenAGroupHasAnOrphanedParentGroupId() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail orphan = new MarketGroupDetail(99, "Orphaned", "desc", 12345, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 99), Map.of(1, root, 99, orphan));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MarketGroupService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        Level originalLevel = logbackLogger.getLevel();
        logbackLogger.setLevel(Level.WARN);
        try {
            List<MarketGroupNodeDto> tree = service.getGroupTree();

            assertThat(tree).hasSize(1);
            assertThat(tree.get(0).getId()).isEqualTo(1);
            assertThat(appender.list)
                    .as("an orphaned group must be logged, not silently dropped")
                    .filteredOn(event -> event.getLevel() == Level.WARN && event.getFormattedMessage().contains("[99]"))
                    .isNotEmpty();
        } finally {
            logbackLogger.detachAppender(appender);
            logbackLogger.setLevel(originalLevel);
        }
    }

    // MEDIUM-4 code-review fix (2026-11-23): a group that is its own parent must not infinite-
    // loop or crash the build - it is simply unreachable from any root (same as a plain orphan)
    // and must be logged, not silently dropped.
    @Test
    void getGroupTree_logsWarnAndDoesNotInfiniteLoop_whenAGroupIsItsOwnParent() {
        MarketGroupDetail root = new MarketGroupDetail(1, "Ships", "desc", null, List.of());
        MarketGroupDetail selfParent = new MarketGroupDetail(7, "SelfParented", "desc", 7, List.of());
        FakeMarketGroupEsiMarketClient fakeClient = new FakeMarketGroupEsiMarketClient(
                List.of(1, 7), Map.of(1, root, 7, selfParent));
        MarketGroupService service = new MarketGroupService(fakeClient, new EsiProperties());

        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MarketGroupService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        Level originalLevel = logbackLogger.getLevel();
        logbackLogger.setLevel(Level.WARN);
        try {
            List<MarketGroupNodeDto> tree = service.getGroupTree();

            assertThat(tree).hasSize(1);
            assertThat(tree.get(0).getId()).isEqualTo(1);
            // Nit fix (2026-11-23): "[7]" (not bare "7") so this can't coincidentally pass on an
            // unrelated "7" elsewhere in the message (e.g. a count, or another group id).
            assertThat(appender.list)
                    .filteredOn(event -> event.getLevel() == Level.WARN && event.getFormattedMessage().contains("[7]"))
                    .isNotEmpty();
        } finally {
            logbackLogger.detachAppender(appender);
            logbackLogger.setLevel(originalLevel);
        }
    }
}
