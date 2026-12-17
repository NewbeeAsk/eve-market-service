package com.eve.eve.services;

/**
 * Thrown by EsiRateLimiter.acquire() when the ESI error budget (X-Esi-Error-Limit-Remain) is
 * still below threshold after the bounded backoff wait. Failing the type_id pull is the safe
 * choice here (Anti-Fallback rule: fail fast rather than hide the problem) - firing the request
 * anyway once the local wait budget runs out, regardless of the real ESI-reported budget, is
 * exactly the thundering-herd pattern that risks an ESI error-limit ban.
 */
public class EsiRateLimitExhaustedException extends RuntimeException {
    public EsiRateLimitExhaustedException(String message) {
        super(message);
    }
}
