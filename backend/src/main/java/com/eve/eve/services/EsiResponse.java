package com.eve.eve.services;

import java.time.Instant;

/**
 * The parsed body of a single ESI HTTP call plus that response's rate-limit feedback headers -
 * both the X-Esi-Error-Limit-* family (rateLimitHeaders) and, on the market-order route only, the
 * independent X-Ratelimit-* / Retry-After family (orderRateLimitHeaders; null on every other
 * route). Returned by value from every EsiMarketClient method (never stored in a shared mutable
 * field), which is what makes EsiMarketClient safe to call concurrently from multiple threads.
 */
public record EsiResponse<T>(T body, EsiRateLimitHeaders rateLimitHeaders,
                              EsiOrderRateLimitHeaders orderRateLimitHeaders, Integer pages, Instant expires) {

    // pages: ESI's X-Pages header (total page count of a paginated route), null when the
    // response carried none. eve-034 sync speedup: paginated walks (bulk region orders, universe
    // types) read it instead of a hardcoded, drift-prone page-end config value.
    // expires: ESI's Expires header (eve-039), null when absent or unparseable. Market history
    // expires at the next downtime, so the sync reuses it until then.

    public EsiResponse(T body, EsiRateLimitHeaders rateLimitHeaders, EsiOrderRateLimitHeaders orderRateLimitHeaders,
                       Integer pages) {
        this(body, rateLimitHeaders, orderRateLimitHeaders, pages, null);
    }

    public EsiResponse(T body, EsiRateLimitHeaders rateLimitHeaders, EsiOrderRateLimitHeaders orderRateLimitHeaders) {
        this(body, rateLimitHeaders, orderRateLimitHeaders, null);
    }

    public EsiResponse(T body, EsiRateLimitHeaders rateLimitHeaders) {
        this(body, rateLimitHeaders, null, null);
    }
}
