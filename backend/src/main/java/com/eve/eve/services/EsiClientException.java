package com.eve.eve.services;

/**
 * Thrown when an ESI HTTP call fails outright, returns a non-2xx HTTP status (always a failure,
 * never silently treated as "no data" - Anti-Silent-Failure rule), or - for the market type_id
 * page list and item detail calls specifically - returns a 2xx body that cannot be parsed into
 * the expected shape. A 2xx body that doesn't match the expected shape for the buy/sell-orders or
 * history endpoints is the one case NOT thrown here: EsiMarketClient treats that as a legitimate
 * empty result (e.g. "no orders") instead of a failure.
 *
 * Critical-1 fix: a non-2xx response is exactly when ESI's X-Esi-Error-Limit-Remain header
 * actually decrements, so this exception carries the HTTP status code and BOTH parsed rate-limit
 * header families (when the failure came from an HTTP response at all - statusCode is null for
 * non-HTTP failures like a connection error, timeout, interrupt, or JSON parse failure) instead
 * of letting the caller's catch block silently lose them, which is what let the rate limiter run
 * blind during exactly the error storms it exists to protect against.
 */
public class EsiClientException extends RuntimeException {

    private final Integer statusCode;
    private final EsiRateLimitHeaders rateLimitHeaders;
    private final EsiOrderRateLimitHeaders orderRateLimitHeaders;

    public EsiClientException(String message, Throwable cause) {
        this(message, cause, null, null, null);
    }

    public EsiClientException(String message, Throwable cause, Integer statusCode,
                               EsiRateLimitHeaders rateLimitHeaders, EsiOrderRateLimitHeaders orderRateLimitHeaders) {
        super(message, cause);
        this.statusCode = statusCode;
        this.rateLimitHeaders = rateLimitHeaders;
        this.orderRateLimitHeaders = orderRateLimitHeaders;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public EsiRateLimitHeaders getRateLimitHeaders() {
        return rateLimitHeaders;
    }

    public EsiOrderRateLimitHeaders getOrderRateLimitHeaders() {
        return orderRateLimitHeaders;
    }
}
