package com.eve.eve.services;

/**
 * Parsed ESI rate-limit feedback headers (X-Esi-Error-Limit-Remain / X-Esi-Error-Limit-Reset).
 * Either field is null when the response did not carry that header.
 */
public record EsiRateLimitHeaders(Integer remain, Integer resetSeconds) {
}
