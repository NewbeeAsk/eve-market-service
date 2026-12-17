package com.eve.eve.services;

/**
 * Parsed market-order-group rate-limit feedback (X-Ratelimit-Used / X-Ratelimit-Limit /
 * Retry-After) observed on ESI's market-order route (buy/sell order calls) - a completely
 * separate token-bucket-style budget from the X-Esi-Error-Limit-* headers tracked by
 * {@link EsiRateLimitHeaders}: live verification found no X-Esi-Error-Limit-* headers at all on
 * this route, and conversely no X-Ratelimit-* headers on the market-types/item-detail routes.
 * Either field is null when the response did not carry that header.
 */
public record EsiOrderRateLimitHeaders(Integer used, Integer limit, Integer retryAfterSeconds) {
}
