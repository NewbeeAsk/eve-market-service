package com.eve.eve.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Externalizes values that used to be hardcoded Java literals inside
 * ManageMarketInformationService.GetItemIdList(): the ESI base URL, the trade hubs pulled
 * (eve-034: now a list of 5, was a single hardcoded region/station pair), and the
 * bounded-concurrency / backoff tuning for the per-type_id ESI calls. Defaults
 * match the previous hardcoded behavior exactly (the single "jita" hub below is byte-for-byte
 * the old regionId=10000002/tradeHubStationId=60003760 pair).
 */
@Component
@ConfigurationProperties(prefix = "esi")
public class EsiProperties {

    // eve-034 code-review fix (M-3): one shared constant instead of a "jita" string literal
    // scattered across MarketController's @RequestParam defaults, SchedulingConfiguration, and
    // ItemOrderBookService.
    public static final String DEFAULT_HUB_SLUG = "jita";

    private String baseUrl = "https://esi.evetech.net";
    // Sent as the User-Agent of every ESI call. CCP asks clients to name the app and a contact so
    // they can reach the operator before blocking it; set via ESI_USER_AGENT (application.properties).
    static final String DEFAULT_USER_AGENT = "EveMarketService";
    private String userAgent = DEFAULT_USER_AGENT;
    // eve-034: replaces the old singular regionId/tradeHubStationId fields with the 5 major
    // trade hubs this system now collects market data for. Defaulted (not left empty) so any
    // code/test constructing a bare `new EsiProperties()` still sees the real, live-verified hub
    // list rather than needing every call site to wire up esi.hubs[n].* itself - matching this
    // class's existing "defaults match the previous hardcoded behavior exactly" convention for
    // every other field below. application.properties also sets these explicitly (belt and
    // braces, same pattern as baseUrl already does).
    private List<Hub> hubs = defaultHubs();
    // eve-034 sync speedup: the old pageStart/pageEnd (market-types list page range, 1..19) is
    // gone - the sync now walks the bulk order book, whose page count comes from ESI's X-Pages
    // header. The hardcoded 19 had already drifted from ESI's real 20 (2026-12-14).
    // Bounds every single ESI HTTP call (Anti-Unbounded-Loop rule applied to blocking I/O, not
    // just loops): without these, one stalled ESI socket would hang a sync forever and leave the
    // single-flight guard stuck "running".
    private long connectTimeoutMillis = 5000;
    private long requestTimeoutMillis = 10000;
    private final Concurrency concurrency = new Concurrency();
    private final OrderRateLimit orderRateLimit = new OrderRateLimit();
    private final Universe universe = new Universe();

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getUserAgent() {
        return userAgent == null || userAgent.isBlank() ? DEFAULT_USER_AGENT : userAgent.strip();
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public List<Hub> getHubs() {
        return hubs;
    }

    public void setHubs(List<Hub> hubs) {
        this.hubs = hubs;
    }

    /**
     * Resolves a configured hub by its slug (e.g. "jita"), case-sensitive - matching how it
     * appears in both application.properties and every API-facing hub query param. Returns
     * empty, never throws, for an unknown slug: callers (ManageMarketInformationService,
     * MarketController) decide how to surface that as a 400 to the client.
     */
    public Optional<Hub> findHubBySlug(String slug) {
        return hubs.stream().filter(hub -> hub.getSlug().equals(slug)).findFirst();
    }

    /**
     * eve-034 code-review fix (M-3): the one shared hub-lookup-and-validate seam. Before this fix,
     * the same "look up a hub slug, throw if unknown" logic was written 3 different ways across
     * ManageMarketInformationService.resolveHub, an inline check in ItemHistoryService.getHistory,
     * and ItemOrderBookService (which threw a different exception type entirely). All 3 now call
     * this instead.
     *
     * @throws com.eve.eve.services.UnknownHubException if slug does not match any configured hub
     */
    public Hub requireHub(String slug) {
        return findHubBySlug(slug)
                .orElseThrow(() -> new com.eve.eve.services.UnknownHubException(slug, hubs));
    }

    private static List<Hub> defaultHubs() {
        List<Hub> defaults = new ArrayList<>();
        defaults.add(new Hub("jita", "Jita", 60003760L, 10000002));
        defaults.add(new Hub("amarr", "Amarr", 60008494L, 10000043));
        defaults.add(new Hub("dodixie", "Dodixie", 60011866L, 10000032));
        defaults.add(new Hub("rens", "Rens", 60004588L, 10000030));
        defaults.add(new Hub("hek", "Hek", 60005686L, 10000042));
        return defaults;
    }

    /**
     * One trade hub to collect market data from: a region to pull orders/types from, restricted
     * down to the one station within it (eve-033's filterToHubStation) before computing profit.
     * A plain JavaBean (getter+setter+no-arg constructor), not a record, so Spring's relaxed
     * @ConfigurationProperties binder can populate a List&lt;Hub&gt; from indexed
     * esi.hubs[n].* properties - the same convention this class already uses for its other
     * nested config classes (Concurrency, OrderRateLimit, Universe), none of which are records
     * either.
     */
    public static class Hub {
        private String slug;
        private String displayName;
        private long stationId;
        private int regionId;

        public Hub() {
        }

        public Hub(String slug, String displayName, long stationId, int regionId) {
            this.slug = slug;
            this.displayName = displayName;
            this.stationId = stationId;
            this.regionId = regionId;
        }

        public String getSlug() {
            return slug;
        }

        public void setSlug(String slug) {
            this.slug = slug;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }

        public long getStationId() {
            return stationId;
        }

        public void setStationId(long stationId) {
            this.stationId = stationId;
        }

        public int getRegionId() {
            return regionId;
        }

        public void setRegionId(int regionId) {
            this.regionId = regionId;
        }
    }

    public long getConnectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    public void setConnectTimeoutMillis(long connectTimeoutMillis) {
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    public long getRequestTimeoutMillis() {
        return requestTimeoutMillis;
    }

    public void setRequestTimeoutMillis(long requestTimeoutMillis) {
        this.requestTimeoutMillis = requestTimeoutMillis;
    }

    public Concurrency getConcurrency() {
        return concurrency;
    }

    public OrderRateLimit getOrderRateLimit() {
        return orderRateLimit;
    }

    public Universe getUniverse() {
        return universe;
    }

    /**
     * Bounded-concurrency and dynamic-backoff tuning for the per-type_id ESI pull. The cap default
     * (20) is deliberately well under ESI's error-limit ban window, not a guess at a flat quota.
     */
    public static class Concurrency {
        private int maxConcurrentTypeIdPulls = 20;
        private int errorLimitRemainThreshold = 5;
        private long backoffPauseMillis = 1000;
        private int maxBackoffIterations = 10;
        // Bounds MarketItemSyncRunner's wait for all type_id pulls to finish (Anti-Unbounded-Loop
        // rule): without this, one stuck ESI call used to be able to hang a sync forever even with
        // per-request timeouts in place, if awaitTermination() itself had no bound.
        private long maxSyncDurationMillis = 7_200_000L;
        // Default reset window (seconds) assumed for a 420 response that doesn't itself carry an
        // X-Esi-Error-Limit-Reset header - matches ESI's documented 60-second error-limit window
        // (HIGH-4 / Critical-1 fix: a 420 must pause ALL new work until this many seconds pass,
        // not be logged-and-moved-past like an ordinary per-type_id failure).
        private int defaultErrorLimitResetSeconds = 60;
        // Safety ceiling (Anti-Unbounded-Loop rule) on how long acquire() will ever pause for a
        // documented ESI reset window, in case a malformed/huge X-Esi-Error-Limit-Reset value is
        // ever reported - observed live reset windows were 10-21s, so 120s leaves ample margin
        // without allowing an unbounded wait.
        private long maxErrorBudgetWaitMillis = 120_000L;
        // Bounded retry-with-backoff for a SINGLE individual ESI call that fails with a
        // transient, already-recognized "error-limited" status (429 or 420) - eve-020:
        // smooths a short burst (observed live: ~10 type_ids' getSellOrders calls 429'ing
        // within ~1-2s of each other at sync start) instead of letting one transient failure
        // permanently abandon that type_id for the whole run. Small and bounded (Anti-Unbounded-
        // Loop rule): this is burst-smoothing, not a long wait - maxErrorBudgetWaitMillis above
        // already owns the "known reset window" case.
        private int maxCallRetries = 3;
        private long callRetryBackoffMillis = 1000;

        public int getMaxConcurrentTypeIdPulls() {
            return maxConcurrentTypeIdPulls;
        }

        public void setMaxConcurrentTypeIdPulls(int maxConcurrentTypeIdPulls) {
            this.maxConcurrentTypeIdPulls = maxConcurrentTypeIdPulls;
        }

        public int getErrorLimitRemainThreshold() {
            return errorLimitRemainThreshold;
        }

        public void setErrorLimitRemainThreshold(int errorLimitRemainThreshold) {
            this.errorLimitRemainThreshold = errorLimitRemainThreshold;
        }

        public long getBackoffPauseMillis() {
            return backoffPauseMillis;
        }

        public void setBackoffPauseMillis(long backoffPauseMillis) {
            this.backoffPauseMillis = backoffPauseMillis;
        }

        public int getMaxBackoffIterations() {
            return maxBackoffIterations;
        }

        public void setMaxBackoffIterations(int maxBackoffIterations) {
            this.maxBackoffIterations = maxBackoffIterations;
        }

        public long getMaxSyncDurationMillis() {
            return maxSyncDurationMillis;
        }

        public void setMaxSyncDurationMillis(long maxSyncDurationMillis) {
            this.maxSyncDurationMillis = maxSyncDurationMillis;
        }

        public int getDefaultErrorLimitResetSeconds() {
            return defaultErrorLimitResetSeconds;
        }

        public void setDefaultErrorLimitResetSeconds(int defaultErrorLimitResetSeconds) {
            this.defaultErrorLimitResetSeconds = defaultErrorLimitResetSeconds;
        }

        public long getMaxErrorBudgetWaitMillis() {
            return maxErrorBudgetWaitMillis;
        }

        public void setMaxErrorBudgetWaitMillis(long maxErrorBudgetWaitMillis) {
            this.maxErrorBudgetWaitMillis = maxErrorBudgetWaitMillis;
        }

        public int getMaxCallRetries() {
            return maxCallRetries;
        }

        public void setMaxCallRetries(int maxCallRetries) {
            this.maxCallRetries = maxCallRetries;
        }

        public long getCallRetryBackoffMillis() {
            return callRetryBackoffMillis;
        }

        public void setCallRetryBackoffMillis(long callRetryBackoffMillis) {
            this.callRetryBackoffMillis = callRetryBackoffMillis;
        }
    }

    /**
     * ESI's market-order route (buy/sell order calls) is governed by a completely separate
     * token-bucket-style budget from the error-limit Concurrency settings above (Critical-2 fix):
     * live verification observed x-ratelimit-group: market-order, x-ratelimit-limit: 12000/15m
     * on that route specifically, with no X-Esi-Error-Limit-* headers at all.
     *
     * eve-034 sync speedup: {@code limit} counts REQUESTS (EsiOrderRateLimiter admits one per
     * acquire()), but ESI's budget is in TOKENS and every 2xx costs 2 (live: X-Ratelimit-Used: 2
     * per call, 2026-12-14) - so 12000 tokens / 2 = 6000 requests per window. The old default of
     * 12000 let the limiter admit twice what ESI allows, leaving the rest to 429s and retries.
     */
    public static class OrderRateLimit {
        private int limit = 6000;
        private long windowMillis = 900_000L;

        public int getLimit() {
            return limit;
        }

        public void setLimit(int limit) {
            this.limit = limit;
        }

        public long getWindowMillis() {
            return windowMillis;
        }

        public void setWindowMillis(long windowMillis) {
            this.windowMillis = windowMillis;
        }
    }

    /**
     * Settings for the one-time ItemMasterSeeder (eve-031 Task 4). eve-034 sync speedup: the
     * universe/types page range (1..54) is gone - the seeder reads the page count from ESI's
     * X-Pages header instead (54 configured had already drifted from ESI's real 55, 2026-12-14).
     */
    public static class Universe {
        // Lets ItemMasterSeeder be gated off entirely (defaulting to the real, intended
        // production behavior) - set to false in test properties so a @SpringBootTest that boots
        // a full context can't fire a real seed against the real ESI API / write to eve_db_test.
        private boolean seedEnabled = true;

        public boolean isSeedEnabled() {
            return seedEnabled;
        }

        public void setSeedEnabled(boolean seedEnabled) {
            this.seedEnabled = seedEnabled;
        }
    }
}
