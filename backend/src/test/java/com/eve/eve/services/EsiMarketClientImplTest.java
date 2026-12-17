package com.eve.eve.services;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the real EsiMarketClientImpl against a real local HTTP server (com.sun.net.httpserver,
 * JDK built-in - no mocking framework, no stub of the class under test: this is the actual network
 * boundary, just pointed at localhost instead of esi.evetech.net, which is the normal way to test
 * an HTTP client without depending on the real external service in automated tests).
 *
 * The concurrency test below is the direct proof that step 1 of eve-005 (extracting
 * EsiMarketClient so request/response are local values, not shared instance fields) actually
 * fixed the thread-safety bug: many concurrent getItemDetail() calls for different type_ids must
 * each get back their own type_id's data, never another thread's.
 */
class EsiMarketClientImplTest {

    private HttpServer server;
    private ExecutorService serverExecutor;
    private EsiMarketClient client;
    private static final int REGION_ID = 10000002;
    // Sentinel type_id for the full-field-deserialization proof test below - distinct from every
    // other type_id this file's handleOrders fixture already handles.
    private static final int FULL_ORDER_FIELDS_TYPE_ID = 777;
    // Sentinel type_id for the unquoted-numeric-location_id pinning test below (eve-033 code
    // review finding #1) - distinct from every other type_id this file's handleOrders fixture
    // already handles.
    private static final int UNQUOTED_NUMERIC_LOCATION_ID_TYPE_ID = 778;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v3/universe/types/", this::handleItemDetail);
        server.createContext("/v1/markets/" + REGION_ID + "/orders/", this::handleOrders);
        server.createContext("/latest/markets/" + REGION_ID + "/history/", this::handleHistory);
        server.createContext("/malformed-ok/v1/markets/" + REGION_ID + "/orders/", this::handleMalformedOkBody);
        server.createContext("/malformed-ok/v1/universe/types/", this::handleMalformedOkBody);
        // Reproduces the review's exact live-verified example: GET .../types/?page=25 -> 404 with
        // x-esi-error-limit-remain: 99 (Critical-1).
        server.createContext("/error-headers-404/v1/universe/types/",
                exchange -> respond(exchange, 404, "{\"error\":\"not found\"}", "99", "45"));
        // eve-021 FIX A: reproduces ESI's real, live-verified history-endpoint behavior - a 404
        // with the exact body ESI sends ({"error":"Type not found!"}) for a type_id with no
        // price-history in this region (e.g. a never-traded blueprint), NOT a malformed/absent
        // type_id and NOT a transient server error.
        server.createContext("/history-404/latest/markets/" + REGION_ID + "/history/",
                exchange -> respond(exchange, 404, "{\"error\":\"Type not found!\"}", "55", "30"));
        server.createContext("/order-error/v1/markets/" + REGION_ID + "/orders/",
                exchange -> respondOrderGroup(exchange, 429, "[]", 12000, 12000, 30));
        server.createContext("/v1/markets/groups/", this::handleMarketGroups);
        // eve-035: POST /universe/names/ - echoes back what it received so a test can prove the
        // ids went out as a JSON array body with a POST.
        server.createContext("/v3/universe/names/", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!"POST".equals(exchange.getRequestMethod()) || !"[60003760,30000142]".equals(requestBody)) {
                respond(exchange, 400, "{\"error\":\"unexpected " + exchange.getRequestMethod() + " " + requestBody + "\"}");
                return;
            }
            respond(exchange, 200, "[{\"category\":\"station\",\"id\":60003760,\"name\":\"Jita IV - Moon 4 - Caldari Navy Assembly Plant\"},"
                    + "{\"category\":\"solar_system\",\"id\":30000142,\"name\":\"Jita\"}]");
        });
        // eve-031 Task 4: ESI's full universe/types list (ALL type_ids, published or not) backing
        // ItemMasterSeeder - distinct from /v1/markets/{regionId}/types/ above (one region's
        // market-types list). Canned body is derived from the page number so a test can prove the
        // page query param actually reached the real HTTP call.
        server.createContext("/v1/universe/types/", this::handleUniverseTypeIds);
        server.createContext("/slow/v3/universe/types/", exchange -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"name\":\"x\",\"type_id\":1,\"group_id\":1}");
        });
        // Without a real multi-threaded executor, the JDK's default HttpServer dispatches every
        // request on ONE thread, which would make the concurrency test below pass even if the
        // client serialized its calls - this is what makes the test's concurrency genuine.
        serverExecutor = Executors.newFixedThreadPool(20);
        server.setExecutor(serverExecutor);
        server.start();

        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        client = new EsiMarketClientImpl(properties);
    }

    @Test
    void getNames_postsTheIdsAsAJsonArray_andParsesTheNames() {
        EsiResponse<List<UniverseName>> response = client.getNames(List.of(60003760L, 30000142L));

        assertThat(response.body()).extracting("name")
                .containsExactly("Jita IV - Moon 4 - Caldari Navy Assembly Plant", "Jita");
        assertThat(response.body()).extracting("category").containsExactly("station", "solar_system");
        assertThat(response.body().get(0).getId()).isEqualTo(60003760L);
    }

    @Test
    void everyRequest_carriesTheConfiguredUserAgent() {
        AtomicReference<String> receivedUserAgent = new AtomicReference<>();
        server.createContext("/user-agent/v3/universe/types/", exchange -> {
            receivedUserAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            respond(exchange, 200, "{\"name\":\"x\",\"type_id\":1,\"group_id\":1}");
        });
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/user-agent");
        properties.setUserAgent("EveMarketService/1.0 (+https://github.com/example/repo)");

        new EsiMarketClientImpl(properties).getItemDetail(1);

        assertThat(receivedUserAgent.get()).isEqualTo("EveMarketService/1.0 (+https://github.com/example/repo)");
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        serverExecutor.shutdownNow();
    }

    private Map<String, String> queryParams(com.sun.net.httpserver.HttpExchange exchange) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) {
            return Map.of();
        }
        Map<String, String> params = new java.util.HashMap<>();
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            params.put(kv[0], kv.length > 1 ? kv[1] : "");
        }
        return params;
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        respond(exchange, status, body, "77", "45");
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body,
                          String errorLimitRemain, String errorLimitReset) throws IOException {
        exchange.getResponseHeaders().set("X-Esi-Error-Limit-Remain", errorLimitRemain);
        exchange.getResponseHeaders().set("X-Esi-Error-Limit-Reset", errorLimitReset);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    // Live verification found the market-order route carries X-Ratelimit-*/Retry-After headers
    // and NO X-Esi-Error-Limit-* headers at all - a completely separate budget (Critical-2).
    private void respondOrderGroup(com.sun.net.httpserver.HttpExchange exchange, int status, String body,
                                    Integer used, Integer limit, Integer retryAfterSeconds) throws IOException {
        if (used != null) {
            exchange.getResponseHeaders().set("X-Ratelimit-Used", String.valueOf(used));
        }
        if (limit != null) {
            exchange.getResponseHeaders().set("X-Ratelimit-Limit", limit + "/15m");
        }
        if (retryAfterSeconds != null) {
            exchange.getResponseHeaders().set("Retry-After", String.valueOf(retryAfterSeconds));
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * eve-034 sync speedup: the bulk, whole-region order book (no type_id filter) - the same
     * /orders/ route, distinguished only by the missing type_id param. Mirrors the live-verified
     * real shape (2026-12-14): unquoted numeric location_id, a type_id per order, X-Pages for the
     * total page count, and the market-order rate-limit headers. Rejects anything but
     * order_type=all so a test proves the client actually requests both sides in one call.
     */
    private void handleRegionOrders(com.sun.net.httpserver.HttpExchange exchange, Map<String, String> params)
            throws IOException {
        if (!"all".equals(params.get("order_type"))) {
            respondOrderGroup(exchange, 400, "{\"error\":\"expected order_type=all\"}", 2, 12000, null);
            return;
        }
        int page = Integer.parseInt(params.get("page"));
        exchange.getResponseHeaders().set("X-Pages", "3");
        respondOrderGroup(exchange, 200,
                "[{\"price\":" + page + ".5,\"location_id\":60003760,\"range\":\"station\",\"is_buy_order\":true,"
                        + "\"type_id\":34,\"volume_remain\":10},"
                        + "{\"price\":" + (page * 2) + ".5,\"location_id\":60008494,\"range\":\"region\",\"is_buy_order\":false,"
                        + "\"type_id\":35,\"volume_remain\":20}]",
                2, 12000, null);
    }

    private void handleUniverseTypeIds(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        int page = Integer.parseInt(queryParams(exchange).get("page"));
        // eve-034 sync speedup: ItemMasterSeeder now derives the page count from X-Pages
        // (live-verified on this route) instead of a hardcoded esi.universe.page-end.
        exchange.getResponseHeaders().set("X-Pages", "55");
        respond(exchange, 200, "[" + (page * 1000 + 1) + "," + (page * 1000 + 2) + "]");
    }

    private void handleItemDetail(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        // A short, deliberate delay so many concurrent client calls are genuinely in flight on
        // the server at once, not just dispatched quickly and serialized in practice.
        try {
            Thread.sleep(15);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String path = exchange.getRequestURI().getPath();
        String typeId = path.substring(path.lastIndexOf('/', path.length() - 2) + 1).replace("/", "");
        respond(exchange, 200,
                "{\"name\":\"Item-" + typeId + "\",\"type_id\":" + typeId + ",\"group_id\":" + (Integer.parseInt(typeId) + 1000) + "}");
    }

    private void handleOrders(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        Map<String, String> params = queryParams(exchange);
        if (!params.containsKey("type_id")) {
            handleRegionOrders(exchange, params);
            return;
        }
        int typeId = Integer.parseInt(params.get("type_id"));
        if (typeId == FULL_ORDER_FIELDS_TYPE_ID) {
            // Realistic full ESI order-element JSON (MEDIUM-1 fix): every OrderDetail field present,
            // each a distinct non-default value, so a mis-mapping can't hide behind a matching default.
            respondOrderGroup(exchange, 200,
                    "[{\"price\":123.45,\"location_id\":\"60003760\",\"range\":\"station\",\"is_buy_order\":true,"
                            + "\"volume_remain\":4500,\"min_volume\":10,\"issued\":\"2026-11-20T10:15:30Z\",\"duration\":90}]",
                    2, 12000, null);
            return;
        }
        if (typeId == UNQUOTED_NUMERIC_LOCATION_ID_TYPE_ID) {
            // eve-033 code review finding #1: every other fixture in this file quotes
            // location_id as a JSON string. This fixture leaves it as an UNQUOTED JSON number
            // (the real ESI shape) to pin down that Jackson still coerces it into OrderDetail's
            // String location_id field as the matching decimal string.
            respondOrderGroup(exchange, 200,
                    "[{\"price\":1.0,\"location_id\":60003760,\"range\":\"station\",\"is_buy_order\":true}]",
                    2, 12000, null);
            return;
        }
        boolean isBuy = "buy".equals(params.get("order_type"));
        double price = isBuy ? typeId : typeId * 2.0;
        respondOrderGroup(exchange, 200,
                "[{\"price\":" + price + ",\"location_id\":\"loc-" + typeId + "\",\"range\":\"region\",\"is_buy_order\":" + isBuy + "}]",
                2, 12000, null);
    }

    private void handleHistory(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        int typeId = Integer.parseInt(queryParams(exchange).get("type_id"));
        respond(exchange, 200,
                "[{\"average\":" + typeId + ",\"highest\":0,\"lowest\":0,\"order_count\":1,\"volume\":1,\"date\":1700000000000}]");
    }

    private void handleBrokenBody(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        respond(exchange, 404, "{\"error\":\"not found\"}");
    }

    // Fixtures below are the EXACT live-verified shapes (curled against the real
    // esi.evetech.net on 2026-11-23): a root group has no "parent_group_id" key at all (id 2),
    // a child group carries one plus a non-empty "types" array (id 61). Any other id 404s, same
    // as the real API does for an unknown market_group_id.
    private void handleMarketGroups(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/v1/markets/groups/")) {
            respond(exchange, 200, "[2,61]");
            return;
        }
        String idPart = path.substring("/v1/markets/groups/".length());
        idPart = idPart.endsWith("/") ? idPart.substring(0, idPart.length() - 1) : idPart;
        int id = Integer.parseInt(idPart);
        // eve-035: like the real ESI, answer some groups with an empty name unless English is
        // asked for explicitly.
        if (!"datasource=tranquility&language=en".equals(exchange.getRequestURI().getQuery())) {
            respond(exchange, 200, "{\"description\":\"\",\"market_group_id\":" + id + ",\"name\":\"\",\"types\":[]}");
            return;
        }
        if (id == 2) {
            respond(exchange, 200,
                    "{\"description\":\"Blueprints & Reactions desc\",\"market_group_id\":2,"
                            + "\"name\":\"Blueprints & Reactions\",\"types\":[]}");
        } else if (id == 61) {
            respond(exchange, 200,
                    "{\"description\":\"Caldari frigate designs.\",\"market_group_id\":61,"
                            + "\"name\":\"Caldari\",\"parent_group_id\":5,\"types\":[582,583,584]}");
        } else {
            respond(exchange, 404, "{\"error\":\"group not found\"}");
        }
    }

    // Simulates ESI returning HTTP 200 with a body that doesn't match the expected shape (not a
    // real ESI behavior, but a shape-change defense) - distinct from handleBrokenBody (non-2xx
    // status), which must now throw instead of falling back.
    private void handleMalformedOkBody(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        respond(exchange, 200, "{\"error\":\"unexpected shape\"}");
    }

    @Test
    void getUniverseTypeIds_parsesBodyAndRateLimitHeaders() {
        EsiResponse<List<Integer>> response = client.getUniverseTypeIds(3);

        assertThat(response.body()).containsExactly(3001, 3002);
        assertThat(response.rateLimitHeaders().remain()).isEqualTo(77);
        assertThat(response.rateLimitHeaders().resetSeconds()).isEqualTo(45);
    }

    @Test
    void getItemDetail_parsesNameTypeIdAndGroupId() {
        EsiResponse<ItemDetail> response = client.getItemDetail(587);

        assertThat(response.body().getName()).isEqualTo("Item-587");
        assertThat(response.body().getType_id()).isEqualTo(587);
        assertThat(response.body().getGroup_id()).isEqualTo(1587);
    }

    @Test
    void getBuyOrders_parsesPriceFromServer() {
        EsiResponse<List<OrderDetail>> response = client.getBuyOrders(REGION_ID, 42);

        assertThat(response.body()).hasSize(1);
        assertThat(response.body().get(0).getPrice()).isEqualTo(42.0);
    }

    @Test
    void getSellOrders_parsesPriceFromServer() {
        EsiResponse<List<OrderDetail>> response = client.getSellOrders(REGION_ID, 42);

        assertThat(response.body()).hasSize(1);
        assertThat(response.body().get(0).getPrice()).isEqualTo(84.0);
    }

    // MEDIUM-1 (eve-023 code review): every existing test for the 4 newly-added OrderDetail
    // fields (volume_remain, min_volume, issued, duration) builds OrderDetail directly via its
    // 8-arg constructor - the real Jackson deserialization path (ESI JSON -> OrderDetail, via
    // this file's real local HTTP server) never exercised those 4 fields, only price. This proves
    // the full deserialization path, not new business logic - one test is enough.
    @Test
    void getBuyOrders_parsesAllOrderDetailFields_fromRealisticEsiJson() {
        EsiResponse<List<OrderDetail>> response = client.getBuyOrders(REGION_ID, FULL_ORDER_FIELDS_TYPE_ID);

        assertThat(response.body()).hasSize(1);
        OrderDetail order = response.body().get(0);
        assertThat(order.getPrice()).isEqualTo(123.45);
        assertThat(order.getLocation_id()).isEqualTo("60003760");
        assertThat(order.getRange()).isEqualTo("station");
        assertThat(order.getVolume_remain()).isEqualTo(4500);
        assertThat(order.getMin_volume()).isEqualTo(10);
        assertThat(order.getIssued()).isEqualTo("2026-11-20T10:15:30Z");
        assertThat(order.getDuration()).isEqualTo(90);
        assertThat(order.isBuyOrder()).isTrue();
    }

    // Regression test: with Lombok's @Getter on a field literally named `is_buy_order`, Jackson
    // derived the property name "_buy_order" from the generated is_buy_order() getter, never
    // matched ESI's "is_buy_order" key, and (FAIL_ON_UNKNOWN_PROPERTIES=false) silently left
    // the flag false for every order. Sell side asserts false explicitly too, so a fix that
    // hard-codes true can't pass.
    @Test
    void getBuyAndSellOrders_deserializeIsBuyOrderFlag_fromEsiJson() {
        assertThat(client.getBuyOrders(REGION_ID, 42).body().get(0).isBuyOrder()).isTrue();
        assertThat(client.getSellOrders(REGION_ID, 42).body().get(0).isBuyOrder()).isFalse();
    }

    // Pinning regression test (eve-033 code review finding #1): MarketItemSyncRunner.
    // filterToHubStation() compares location_id as a String via
    // String.valueOf(esiProperties.getTradeHubStationId()).equals(order.getLocation_id()). Every
    // other fixture in this file quotes location_id as a JSON string; this proves Jackson still
    // coerces the real, UNQUOTED numeric ESI shape into the matching decimal string. If this ever
    // regressed, every order would silently fail the station filter and a sync could report
    // success while persisting zero snapshots (see the eve-032 "no orders at hub" skip path).
    @Test
    void getBuyOrders_coercesUnquotedNumericLocationId_toMatchingDecimalString() {
        EsiResponse<List<OrderDetail>> response = client.getBuyOrders(REGION_ID, UNQUOTED_NUMERIC_LOCATION_ID_TYPE_ID);

        assertThat(response.body()).hasSize(1);
        assertThat(response.body().get(0).getLocation_id()).isEqualTo("60003760");
    }

    @Test
    void getHistory_parsesLatestDayAverage() {
        EsiResponse<List<HistoryDetail>> response = client.getHistory(REGION_ID, 42);

        assertThat(response.body()).hasSize(1);
        assertThat(response.body().get(0).getAverage()).isEqualTo(42.0);
    }

    @Test
    void getUniverseTypeIds_throwsEsiClientException_whenServerReturns200WithUnparseableBody() {
        // Distinct from the non-2xx-status test above: here the status IS 200, only the body
        // fails to parse as the expected List<Integer> shape - this is executeRequired's own
        // JSON-parse-failure path, which getBuyOrders/etc.'s executeWithFallback does NOT share
        // (that one falls back to an empty list instead of throwing for this exact scenario).
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/malformed-ok");
        EsiMarketClient clientForMalformedOk = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForMalformedOk.getUniverseTypeIds(1))
                .isInstanceOf(EsiClientException.class);
    }

    @Test
    void getBuyOrders_returnsEmptyList_insteadOfThrowing_whenServerReturns200WithUnexpectedBodyShape() {
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/malformed-ok");
        EsiMarketClient clientForMalformedOk = new EsiMarketClientImpl(properties);

        EsiResponse<List<OrderDetail>> response = clientForMalformedOk.getBuyOrders(REGION_ID, 1);

        assertThat(response.body()).isEmpty();
    }

    @Test
    void getBuyOrders_throwsEsiClientException_insteadOfFallingBack_whenServerReturnsNon2xxStatus() {
        // Body is a perfectly valid, well-shaped array - only the HTTP status is bad. This proves
        // the fix checks the status code itself, not just whether the body happens to parse.
        server.createContext("/status-500/v1/markets/" + REGION_ID + "/orders/", exchange -> respond(exchange, 500, "[]"));
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/status-500");
        EsiMarketClient clientForServerError = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForServerError.getBuyOrders(REGION_ID, 1))
                .isInstanceOf(EsiClientException.class);
    }

    @Test
    void getUniverseTypeIds_throwsEsiClientException_whenServerReturnsNon2xxStatus_evenWithWellShapedBody() {
        server.createContext("/status-420/v1/universe/types/", exchange -> respond(exchange, 420, "[1,2,3]"));
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/status-420");
        EsiMarketClient clientForErrorLimited = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForErrorLimited.getUniverseTypeIds(1))
                .isInstanceOf(EsiClientException.class);
    }

    @Test
    void getUniverseTypeIds_returnsNullRemain_insteadOfThrowing_whenRateLimitHeaderIsNotANumber() {
        server.createContext("/bad-header/v1/universe/types/", exchange -> {
            exchange.getResponseHeaders().set("X-Esi-Error-Limit-Remain", "not-a-number");
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            byte[] bytes = "[1]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/bad-header");
        EsiMarketClient clientWithBadHeader = new EsiMarketClientImpl(properties);

        EsiResponse<List<Integer>> response = clientWithBadHeader.getUniverseTypeIds(1);

        assertThat(response.body()).containsExactly(1);
        assertThat(response.rateLimitHeaders().remain()).isNull();
    }

    @Test
    void concurrentGetItemDetailCalls_eachReturnTheirOwnTypeIdsData_withNoCrossThreadCorruption()
            throws InterruptedException {
        int typeIdCount = 50;
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch done = new CountDownLatch(typeIdCount);
        AtomicInteger mismatches = new AtomicInteger(0);
        // A caught-and-counted failure, unlike a Runnable submitted via ExecutorService.submit()
        // whose Future is discarded: that would silently swallow any exception and let this test
        // pass even if every call threw, which is why we track successes explicitly instead.
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger exceptions = new AtomicInteger(0);

        for (int i = 1; i <= typeIdCount; i++) {
            int typeId = i;
            pool.submit(() -> {
                try {
                    EsiResponse<ItemDetail> response = client.getItemDetail(typeId);
                    if (response.body().getName().equals("Item-" + typeId)
                            && response.body().getType_id().equals(typeId)) {
                        successes.incrementAndGet();
                    } else {
                        mismatches.incrementAndGet();
                    }
                } catch (RuntimeException e) {
                    exceptions.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();
        assertThat(exceptions.get()).isZero();
        assertThat(mismatches.get()).isZero();
        assertThat(successes.get()).isEqualTo(typeIdCount);
    }

    @Test
    void getUniverseTypeIds_attachesStatusCodeAndRateLimitHeaders_toTheThrownException_whenServerReturnsNon2xxStatus() {
        // Critical-1 fix: a non-2xx response's rate-limit headers must travel WITH the exception
        // instead of being dropped at the throw site - this is the review's exact live-verified
        // scenario (404 with x-esi-error-limit-remain: 99).
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/error-headers-404");
        EsiMarketClient clientForErrorHeaders = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForErrorHeaders.getUniverseTypeIds(1))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> {
                    EsiClientException esiException = (EsiClientException) e;
                    assertThat(esiException.getStatusCode()).isEqualTo(404);
                    assertThat(esiException.getRateLimitHeaders().remain()).isEqualTo(99);
                    assertThat(esiException.getRateLimitHeaders().resetSeconds()).isEqualTo(45);
                });
    }

    @Test
    void getBuyOrders_parsesOrderRateLimitHeaders_onSuccess() {
        // Critical-2 fix: the market-order route's own X-Ratelimit-* headers (a completely
        // separate budget from X-Esi-Error-Limit-*) must be parsed, including the compound
        // "12000/15m" limit value format live-verified on this route.
        EsiResponse<List<OrderDetail>> response = client.getBuyOrders(REGION_ID, 42);

        assertThat(response.orderRateLimitHeaders()).isNotNull();
        assertThat(response.orderRateLimitHeaders().used()).isEqualTo(2);
        assertThat(response.orderRateLimitHeaders().limit()).isEqualTo(12000);
    }

    @Test
    void getUniverseTypeIds_leavesOrderRateLimitHeadersNull_onARouteThatDoesNotSendThem() {
        EsiResponse<List<Integer>> response = client.getUniverseTypeIds(3);

        assertThat(response.orderRateLimitHeaders()).isNull();
    }

    @Test
    void getBuyOrders_attachesOrderRateLimitHeaders_toTheThrownException_whenServerReturnsNon2xxStatus() {
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/order-error");
        EsiMarketClient clientForOrderError = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForOrderError.getBuyOrders(REGION_ID, 1))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> {
                    EsiClientException esiException = (EsiClientException) e;
                    assertThat(esiException.getStatusCode()).isEqualTo(429);
                    assertThat(esiException.getOrderRateLimitHeaders().used()).isEqualTo(12000);
                    assertThat(esiException.getOrderRateLimitHeaders().limit()).isEqualTo(12000);
                    assertThat(esiException.getOrderRateLimitHeaders().retryAfterSeconds()).isEqualTo(30);
                });
    }

    @Test
    void getHistory_returnsEmptyListWithRateLimitHeaders_whenServerReturns404() {
        // eve-021 FIX A: live-verified against the real ESI API (2026-11-21) - GET
        // .../markets/10000002/history/?type_id=82509 returns 404 {"error":"Type not found!"}
        // reproducibly (3/3 attempts), even though GET /v3/universe/types/82509/ returns 200
        // with a real name ("Placeholder Sov Hub Upgrade 3 Blueprint"). This confirms the
        // history endpoint specifically uses 404 to mean "no price-history data exists for this
        // type_id in this region" - a legitimate, permanent, deterministic state (blueprints,
        // SKINs, sov-upgrade items never trade on the market), NOT "type_id doesn't exist" and
        // NOT a transient server problem. This narrow, endpoint-specific carve-out must return an
        // empty list instead of throwing, while still carrying the real rate-limit headers a 404
        // response genuinely sends (Critical-1 discipline: a 404 still decrements
        // X-Esi-Error-Limit-Remain, and that feedback must never be silently dropped just because
        // this is no longer an exception path).
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/history-404");
        EsiMarketClient clientForHistoryNotFound = new EsiMarketClientImpl(properties);

        EsiResponse<List<HistoryDetail>> response = clientForHistoryNotFound.getHistory(REGION_ID, 82509);

        assertThat(response.body()).isEmpty();
        assertThat(response.rateLimitHeaders().remain()).isEqualTo(55);
        assertThat(response.rateLimitHeaders().resetSeconds()).isEqualTo(30);
    }

    @Test
    void getItemDetail_throwsEsiClientException_whenServerReturns404() {
        // Regression guard for the eve-021 FIX A carve-out above: a 404 is ONLY "no data" on
        // getHistory. getItemDetail must keep treating any non-2xx status (404 included) as a
        // real failure (Anti-Silent-Failure) - this endpoint was never part of the carve-out, and
        // nothing about adding a per-call-site flag to sendRequest/executeWithFallback may change
        // that for an endpoint that didn't opt in.
        server.createContext("/broken/v3/universe/types/", this::handleBrokenBody);
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/broken");
        EsiMarketClient brokenClient = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> brokenClient.getItemDetail(1))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> assertThat(((EsiClientException) e).getStatusCode()).isEqualTo(404));
    }

    @Test
    void getBuyOrders_throwsEsiClientException_whenServerReturns404() {
        // Same regression guard as above, for the OTHER executeWithFallback call site
        // (getBuyOrders/getSellOrders share that method with getHistory) - proves the new
        // notFoundMeansNoData flag is opt-in per call site, not a global "404 is fine on
        // executeWithFallback" change.
        server.createContext("/broken/v1/markets/" + REGION_ID + "/orders/", this::handleBrokenBody);
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/broken");
        EsiMarketClient brokenClient = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> brokenClient.getBuyOrders(REGION_ID, 1))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> assertThat(((EsiClientException) e).getStatusCode()).isEqualTo(404));
    }

    @Test
    void getHistory_logsAtDebug_whenThe404CarveOutFires() {
        // Anti-Silent-Failure follow-up (eve-021 FIX A code review, optional-2): the 404 carve-out
        // above silently swallowed a real HTTP status into an empty-list result with zero trace in
        // the logs - if ESI ever moved/retired this route, every history call would 404 and every
        // item would quietly get cashFlow=0 history with no log evidence anywhere. DEBUG, not WARN,
        // because a 404 for a genuinely untraded item is the routine/expected case, not a warning.
        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(EsiMarketClientImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        logbackLogger.setLevel(Level.DEBUG);
        try {
            EsiProperties properties = new EsiProperties();
            properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/history-404");
            EsiMarketClient clientForHistoryNotFound = new EsiMarketClientImpl(properties);

            clientForHistoryNotFound.getHistory(REGION_ID, 82509);

            assertThat(appender.list)
                    .filteredOn(event -> event.getLevel() == Level.DEBUG)
                    .filteredOn(event -> event.getFormattedMessage().contains("82509"))
                    .isNotEmpty();
        } finally {
            logbackLogger.detachAppender(appender);
        }
    }

    @Test
    void getHistory_throwsEsiClientException_whenServerReturnsNon404NonSuccessStatus() {
        // Regression guard, narrower than the existing broken/* 404 guards above: proves the
        // notFoundMeansNoData carve-out is keyed on the EXACT status 404, not "any failure status
        // on this endpoint". 500 is a genuine server error, not ESI's documented "no history"
        // signal - getHistory must still throw for it exactly like any other non-2xx status, so
        // nobody can silently widen the carve-out to "any failure means empty history" without
        // this test catching it.
        server.createContext("/history-500/latest/markets/" + REGION_ID + "/history/",
                exchange -> respond(exchange, 500, "{\"error\":\"internal server error\"}"));
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/history-500");
        EsiMarketClient clientForHistoryServerError = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForHistoryServerError.getHistory(REGION_ID, 82509))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> assertThat(((EsiClientException) e).getStatusCode()).isEqualTo(500));
    }

    @Test
    void getItemDetail_restoresInterruptFlag_insteadOfSwallowingIt_whenInterruptedWhileWaitingForResponse()
            throws InterruptedException {
        // MEDIUM-5 fix: sendRequest's InterruptedException handling must restore the interrupt
        // flag via Thread.currentThread().interrupt(), not swallow it.
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/slow");
        properties.setRequestTimeoutMillis(10_000);
        EsiMarketClient slowClient = new EsiMarketClientImpl(properties);

        AtomicBoolean threwEsiClientException = new AtomicBoolean(false);
        AtomicBoolean interruptFlagRestored = new AtomicBoolean(false);
        Thread worker = new Thread(() -> {
            try {
                slowClient.getItemDetail(1);
            } catch (EsiClientException e) {
                threwEsiClientException.set(true);
                interruptFlagRestored.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        Thread.sleep(200);
        worker.interrupt();
        worker.join(5000);

        assertThat(threwEsiClientException.get()).isTrue();
        assertThat(interruptFlagRestored.get()).isTrue();
    }

    @Test
    void getMarketGroupIds_parsesFlatListOfIntegers() {
        EsiResponse<List<Integer>> response = client.getMarketGroupIds();

        assertThat(response.body()).containsExactly(2, 61);
    }

    @Test
    void getMarketGroup_parsesRootGroupWithNoParentGroupId() {
        EsiResponse<com.eve.eve.models.MarketGroupDetail> response = client.getMarketGroup(2);

        assertThat(response.body().getMarketGroupId()).isEqualTo(2);
        assertThat(response.body().getName()).isEqualTo("Blueprints & Reactions");
        assertThat(response.body().getParentGroupId()).isNull();
        assertThat(response.body().getTypeIds()).isEmpty();
    }

    @Test
    void getMarketGroup_parsesChildGroupWithParentGroupIdAndTypeIds() {
        EsiResponse<com.eve.eve.models.MarketGroupDetail> response = client.getMarketGroup(61);

        assertThat(response.body().getMarketGroupId()).isEqualTo(61);
        assertThat(response.body().getName()).isEqualTo("Caldari");
        assertThat(response.body().getParentGroupId()).isEqualTo(5);
        assertThat(response.body().getTypeIds()).containsExactly(582, 583, 584);
    }

    @Test
    void getMarketGroup_throwsEsiClientException_whenServerReturns404() {
        assertThatThrownBy(() -> client.getMarketGroup(999))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> assertThat(((EsiClientException) e).getStatusCode()).isEqualTo(404));
    }

    @Test
    void getMarketGroupIds_throwsEsiClientException_whenServerReturnsNon2xxStatus() {
        server.createContext("/broken/v1/markets/groups/", this::handleBrokenBody);
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/broken");
        EsiMarketClient brokenClient = new EsiMarketClientImpl(properties);

        assertThatThrownBy(brokenClient::getMarketGroupIds)
                .isInstanceOf(EsiClientException.class);
    }

    @Test
    void getUniverseTypeIds_exposesTheXPagesHeader_asTheResponsesPageCount() {
        EsiResponse<List<Integer>> response = client.getUniverseTypeIds(1);

        assertThat(response.pages()).isEqualTo(55);
    }

    @Test
    void getRegionOrders_requestsBothSidesForTheGivenPage_andParsesOrdersWithTypeIdAndPageCount() {
        EsiResponse<List<OrderDetail>> response = client.getRegionOrders(REGION_ID, 2);

        assertThat(response.pages()).isEqualTo(3);
        assertThat(response.body()).hasSize(2);
        OrderDetail buy = response.body().get(0);
        assertThat(buy.getPrice()).isEqualTo(2.5); // derived from page=2: proves the page param was sent
        assertThat(buy.getType_id()).isEqualTo(34);
        assertThat(buy.getLocation_id()).isEqualTo("60003760");
        assertThat(buy.isBuyOrder()).isTrue();
        OrderDetail sell = response.body().get(1);
        assertThat(sell.getType_id()).isEqualTo(35);
        assertThat(sell.isBuyOrder()).isFalse();
        assertThat(response.orderRateLimitHeaders().used()).isEqualTo(2);
        assertThat(response.orderRateLimitHeaders().limit()).isEqualTo(12000);
    }

    @Test
    void getRegionOrders_throwsWithOrderRateLimitHeaders_whenServerReturnsNon2xxStatus() {
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/order-error");
        EsiMarketClient clientForOrderError = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForOrderError.getRegionOrders(REGION_ID, 1))
                .isInstanceOf(EsiClientException.class)
                .satisfies(e -> {
                    EsiClientException esiException = (EsiClientException) e;
                    assertThat(esiException.getStatusCode()).isEqualTo(429);
                    assertThat(esiException.getOrderRateLimitHeaders().retryAfterSeconds()).isEqualTo(30);
                });
    }

    @Test
    void getRegionOrders_throws_insteadOfFallingBackToEmpty_whenServerReturns200WithUnparseableBody() {
        // Unlike getBuyOrders' empty-list fallback: an unreadable page of the bulk order book
        // must fail the whole hub sync, never silently become "no orders on this page" (which
        // would quietly produce wrong best prices for every type_id on it).
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/malformed-ok");
        EsiMarketClient clientForMalformedOk = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> clientForMalformedOk.getRegionOrders(REGION_ID, 1))
                .isInstanceOf(EsiClientException.class);
    }

    @Test
    void getUniverseTypeIds_hitsTheUniverseTypesEndpointAndParsesFlatListOfIntegers() {
        EsiResponse<List<Integer>> response = client.getUniverseTypeIds(1);

        // 1001/1002 only come back if the real call hit GET .../v1/universe/types/?page=1 -
        // handleUniverseTypeIds derives the body from the page number specifically to prove this.
        assertThat(response.body()).containsExactly(1001, 1002);
    }

    @Test
    void getUniverseTypeIds_throwsEsiClientException_whenServerReturnsNon2xxStatus() {
        server.createContext("/broken/v1/universe/types/", this::handleBrokenBody);
        EsiProperties properties = new EsiProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort() + "/broken");
        EsiMarketClient brokenClient = new EsiMarketClientImpl(properties);

        assertThatThrownBy(() -> brokenClient.getUniverseTypeIds(1))
                .isInstanceOf(EsiClientException.class);
    }
}
