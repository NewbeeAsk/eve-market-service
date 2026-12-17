package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.ItemDetail;
import com.eve.eve.models.MarketGroupDetail;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * Real ESI HTTP implementation of EsiMarketClient. HttpClient is itself thread-safe and is held
 * as a single shared instance field, but every per-request value (the HttpRequest built, the
 * HttpResponse received) is a local variable returned to the caller - never a shared mutable
 * field - which is what makes this class safe to call concurrently from many threads (fixing the
 * bug where ManageMarketInformationService stored requestClient/response as instance fields).
 */
@Component
public class EsiMarketClientImpl implements EsiMarketClient {

    private static final Logger log = LoggerFactory.getLogger(EsiMarketClientImpl.class);
    // eve-021 FIX A constants: see sendRequest's notFoundMeansNoData carve-out.
    private static final int HTTP_STATUS_NOT_FOUND = 404;
    private static final String EMPTY_JSON_ARRAY_BODY = "[]";

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final EsiProperties esiProperties;

    public EsiMarketClientImpl(EsiProperties esiProperties) {
        this.esiProperties = esiProperties;
        // Bounded connect + per-request timeouts (EsiProperties) so one stalled ESI socket can't
        // hang a sync forever (Anti-Unbounded-Loop rule applied to blocking I/O).
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(esiProperties.getConnectTimeoutMillis()))
                .build();
        this.mapper = new ObjectMapper();
        this.mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    /**
     * eve-034 sync speedup: one page of the WHOLE region's order book (both sides, every type_id)
     * - ~1000 orders per page, page count in X-Pages (EsiResponse.pages()). Live-verified
     * 2026-12-14: The Forge is 427 pages, fetched in ~17s, versus ~39,400 per-type_id buy/sell
     * calls before. executeRequired (not executeWithFallback): an unreadable page must fail the
     * hub sync, never silently become "no orders" and skew every best price on it.
     */
    @Override
    public EsiResponse<List<OrderDetail>> getRegionOrders(int regionId, int page) {
        String uri = esiProperties.getBaseUrl() + "/v1/markets/" + regionId
                + "/orders/?datasource=tranquility&order_type=all&page=" + page;
        return executeRequired(uri, new TypeReference<List<OrderDetail>>() {
        });
    }

    @Override
    public EsiResponse<ItemDetail> getItemDetail(int typeId) {
        String uri = esiProperties.getBaseUrl() + "/v3/universe/types/" + typeId
                + "/?datasource=tranquility&language=en";
        return executeRequired(uri, new TypeReference<ItemDetail>() {
        });
    }

    @Override
    public EsiResponse<List<OrderDetail>> getBuyOrders(int regionId, int typeId) {
        String uri = esiProperties.getBaseUrl() + "/v1/markets/" + regionId
                + "/orders/?datasource=tranquility&order_type=buy&page=1&type_id=" + typeId;
        return executeWithFallback(uri, new TypeReference<List<OrderDetail>>() {
        }, List.of());
    }

    @Override
    public EsiResponse<List<OrderDetail>> getSellOrders(int regionId, int typeId) {
        String uri = esiProperties.getBaseUrl() + "/v1/markets/" + regionId
                + "/orders/?datasource=tranquility&order_type=sell&page=1&type_id=" + typeId;
        return executeWithFallback(uri, new TypeReference<List<OrderDetail>>() {
        }, List.of());
    }

    @Override
    public EsiResponse<List<HistoryDetail>> getHistory(int regionId, int typeId) {
        String uri = esiProperties.getBaseUrl() + "/latest/markets/" + regionId
                + "/history/?datasource=tranquility&type_id=" + typeId;
        // eve-021 FIX A: live-verified against the real ESI API (2026-11-21) - this endpoint
        // specifically returns 404 {"error":"Type not found!"} to mean "no price-history data
        // exists for this type_id in this region" (confirmed for type_id 82509, a real,
        // currently-existing blueprint that has simply never traded on the market), NOT "this
        // type_id doesn't exist" and NOT a transient server problem. That is a legitimate,
        // permanent, deterministic empty result - not a failure - so this is the one call site
        // that opts into treating 404 as "no data" (see notFoundMeansNoData below). No other
        // EsiMarketClient method passes true here; a 404 on any of them still throws exactly as
        // before (Anti-Silent-Failure rule).
        return executeWithFallback(uri, new TypeReference<List<HistoryDetail>>() {
        }, List.of(), true);
    }

    @Override
    public EsiResponse<List<Integer>> getMarketGroupIds() {
        String uri = esiProperties.getBaseUrl() + "/v1/markets/groups/?datasource=tranquility";
        return executeRequired(uri, new TypeReference<List<Integer>>() {
        });
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId) {
        return getMarketGroup(marketGroupId, "en");
    }

    @Override
    public EsiResponse<MarketGroupDetail> getMarketGroup(int marketGroupId, String language) {
        // eve-035: English names explicitly. ESI caches each language variant separately and a
        // few cached entries have an empty name - MarketGroupService re-asks those in another
        // variant (live-verified 2026-12-16).
        String uri = esiProperties.getBaseUrl() + "/v1/markets/groups/" + marketGroupId
                + "/?datasource=tranquility" + (language == null ? "" : "&language=" + language);
        return executeRequired(uri, new TypeReference<MarketGroupDetail>() {
        });
    }

    @Override
    public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
        String uri = esiProperties.getBaseUrl() + "/v1/universe/types/?datasource=tranquility&page=" + page;
        return executeRequired(uri, new TypeReference<List<Integer>>() {
        });
    }

    @Override
    public EsiResponse<List<UniverseName>> getNames(List<Long> ids) {
        String uri = esiProperties.getBaseUrl() + "/v3/universe/names/?datasource=tranquility";
        String jsonBody;
        try {
            jsonBody = mapper.writeValueAsString(ids);
        } catch (JsonProcessingException e) {
            throw new EsiClientException("Failed to serialize ids for " + uri, e);
        }
        return parseRequired(uri, sendRequest(uri, false, jsonBody), new TypeReference<List<UniverseName>>() {
        });
    }

    private <T> EsiResponse<T> executeRequired(String uri, TypeReference<T> typeRef) {
        return parseRequired(uri, sendRequest(uri), typeRef);
    }

    private <T> EsiResponse<T> parseRequired(String uri, RawHttpResult raw, TypeReference<T> typeRef) {
        T body;
        try {
            body = mapper.readValue(raw.body(), typeRef);
        } catch (JsonProcessingException e) {
            throw new EsiClientException("Failed to parse required ESI response from " + uri, e);
        }
        return new EsiResponse<>(body, raw.rateLimitHeaders(), raw.orderRateLimitHeaders(), raw.pages(), raw.expires());
    }

    private <T> EsiResponse<T> executeWithFallback(String uri, TypeReference<T> typeRef, T fallback) {
        return executeWithFallback(uri, typeRef, fallback, false);
    }

    /**
     * eve-021 FIX A: {@code notFoundMeansNoData} is a narrow, per-call-site opt-in - only
     * getHistory passes {@code true} (see its Javadoc for the live-verified evidence). It is NOT
     * a general "404 is sometimes fine" rule: getBuyOrders/getSellOrders call the 3-arg overload
     * above, which defaults it to {@code false}, so a 404 on those routes still throws exactly as
     * it always has.
     */
    private <T> EsiResponse<T> executeWithFallback(String uri, TypeReference<T> typeRef, T fallback,
                                                     boolean notFoundMeansNoData) {
        RawHttpResult raw = sendRequest(uri, notFoundMeansNoData);
        T body;
        try {
            body = mapper.readValue(raw.body(), typeRef);
        } catch (JsonProcessingException e) {
            log.warn("ESI response from {} was not in the expected shape, using fallback: {}", uri, e.getMessage());
            body = fallback;
        }
        return new EsiResponse<>(body, raw.rateLimitHeaders(), raw.orderRateLimitHeaders(), raw.pages(), raw.expires());
    }

    private RawHttpResult sendRequest(String uri) {
        return sendRequest(uri, false);
    }

    private RawHttpResult sendRequest(String uri, boolean notFoundMeansNoData) {
        return sendRequest(uri, notFoundMeansNoData, null);
    }

    // jsonBody null = GET; otherwise POST with that JSON body (only /universe/names/ needs it).
    private RawHttpResult sendRequest(String uri, boolean notFoundMeansNoData, String jsonBody) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(new URI(uri))
                    .header("User-Agent", esiProperties.getUserAgent())
                    .timeout(Duration.ofMillis(esiProperties.getRequestTimeoutMillis()));
            HttpRequest request = jsonBody == null
                    ? builder.GET().build()
                    : builder.header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonBody)).build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            // Critical-1 fix: extract BOTH rate-limit header families BEFORE checking the status
            // code. ESI's X-Esi-Error-Limit-Remain only meaningfully decrements on error
            // responses, so extracting headers only on the (never-reached, below) success path
            // silently dropped exactly the feedback the rate limiter most needs during an error
            // storm (ESI 5xx, a run of 404s, or 420s).
            EsiRateLimitHeaders rateLimitHeaders = extractRateLimitHeaders(response);
            EsiOrderRateLimitHeaders orderRateLimitHeaders = extractOrderRateLimitHeaders(response);
            Integer pages = response.headers().firstValue("X-Pages").map(this::parseIntOrNull).orElse(null);
            // eve-039: when ESI's cached copy of this response expires (market history: the next
            // downtime), so the sync can reuse it until then instead of re-downloading it.
            Instant expires = response.headers().firstValue("Expires").map(this::parseHttpDateOrNull).orElse(null);
            // A non-2xx status (e.g. 420 error-limited, 404, 500, 503) must never be treated as
            // "no orders"/"no history" by executeWithFallback's parse-failure fallback below - it
            // is a real failure and has to be reported as one (Anti-Fallback / Anti-Silent-Failure
            // rules), not silently saved as fabricated empty data. The parsed headers travel WITH
            // the exception so the caller can still record them into the rate limiter.
            //
            // eve-021 FIX A: the ONE deliberate, narrow exception to the above - when the caller
            // (getHistory only) has opted in via notFoundMeansNoData and ESI returned exactly 404,
            // that is a confirmed, endpoint-specific "no price-history data" signal, not a
            // failure. Returning an empty-array body here lets it flow through the existing JSON
            // parse step below like any other empty 2xx result would, while rateLimitHeaders
            // (already extracted above, before this check) is still returned normally - a 404
            // still genuinely carries ESI's rate-limit feedback and that must not be dropped just
            // because this path no longer throws.
            int status = response.statusCode();
            if (notFoundMeansNoData && status == HTTP_STATUS_NOT_FOUND) {
                // Anti-Silent-Failure follow-up (eve-021 FIX A code review): a 404 here is the
                // normal, expected case for a never-traded type_id, not a problem - DEBUG (not
                // WARN) keeps a sync with hundreds of legitimately-untraded items from flooding
                // logs, while still leaving a trace that this carve-out fired, so an actual
                // endpoint outage (every history call starting to 404) would be observable instead
                // of silently turning into "no history" for everything.
                log.debug("ESI returned 404 for {} - treating as no price-history data (empty list)", uri);
                return new RawHttpResult(EMPTY_JSON_ARRAY_BODY, rateLimitHeaders, orderRateLimitHeaders, pages, expires);
            }
            if (status < 200 || status >= 300) {
                throw new EsiClientException("ESI request to " + uri + " failed with HTTP status " + status,
                        null, status, rateLimitHeaders, orderRateLimitHeaders);
            }
            return new RawHttpResult(response.body(), rateLimitHeaders, orderRateLimitHeaders, pages, expires);
        } catch (URISyntaxException | IOException e) {
            throw new EsiClientException("ESI request failed for " + uri, e);
        } catch (InterruptedException e) {
            // MEDIUM-5 fix: restore the interrupt flag instead of swallowing it. The worker still
            // exits today via the executor's shutdown mechanics regardless, but callers further up
            // the stack must be able to observe that this thread was interrupted.
            Thread.currentThread().interrupt();
            throw new EsiClientException("ESI request failed for " + uri, e);
        }
    }

    private EsiRateLimitHeaders extractRateLimitHeaders(HttpResponse<String> response) {
        Integer remain = response.headers().firstValue("X-Esi-Error-Limit-Remain")
                .map(this::parseIntOrNull).orElse(null);
        Integer reset = response.headers().firstValue("X-Esi-Error-Limit-Reset")
                .map(this::parseIntOrNull).orElse(null);
        return new EsiRateLimitHeaders(remain, reset);
    }

    /**
     * Critical-2 fix: parses the market-order route's independent X-Ratelimit-Used /
     * X-Ratelimit-Limit / Retry-After headers (live-verified: that route sends these and no
     * X-Esi-Error-Limit-* headers at all). X-Ratelimit-Limit is a compound value
     * (e.g. "12000/15m"), so only the leading integer is parsed out of it. Returns null (not a
     * header-of-all-nulls record) when none of the three headers were present, so callers can
     * cheaply tell "not an order-group response" apart from "order-group response with partial
     * headers".
     */
    private EsiOrderRateLimitHeaders extractOrderRateLimitHeaders(HttpResponse<String> response) {
        Integer used = response.headers().firstValue("X-Ratelimit-Used")
                .map(this::parseIntOrNull).orElse(null);
        Integer limit = response.headers().firstValue("X-Ratelimit-Limit")
                .map(this::parseRatelimitLimit).orElse(null);
        Integer retryAfter = response.headers().firstValue("Retry-After")
                .map(this::parseIntOrNull).orElse(null);
        if (used == null && limit == null && retryAfter == null) {
            return null;
        }
        return new EsiOrderRateLimitHeaders(used, limit, retryAfter);
    }

    private Integer parseRatelimitLimit(String value) {
        String numericPart = value.contains("/") ? value.substring(0, value.indexOf('/')) : value;
        return parseIntOrNull(numericPart);
    }

    private Integer parseIntOrNull(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            log.warn("ESI rate-limit header value '{}' was not a valid integer, ignoring it", value);
            return null;
        }
    }

    // An unparseable Expires (RFC 1123 date expected) just means "don't reuse": null.
    private Instant parseHttpDateOrNull(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private record RawHttpResult(String body, EsiRateLimitHeaders rateLimitHeaders,
                                  EsiOrderRateLimitHeaders orderRateLimitHeaders, Integer pages, Instant expires) {
    }
}
