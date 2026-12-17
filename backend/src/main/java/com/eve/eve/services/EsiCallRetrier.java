package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;

import java.net.http.HttpTimeoutException;
import java.util.function.Consumer;

/**
 * Bounded retry-with-backoff wrapper for a SINGLE individual ESI call, extracted out of
 * MarketItemSyncRunner to keep that class under this project's 300-line class guideline
 * (eve-020). Retries ONLY an EsiClientException whose HTTP status is one of a confirmed-transient
 * set - every other failure (null statusCode, any other HTTP status, or any non-EsiClientException
 * RuntimeException) propagates on the first attempt with no retry at all, so this is strictly
 * additive on top of the pre-existing failure behavior. Attempt count is bounded by
 * EsiProperties.Concurrency.maxCallRetries (Anti-Unbounded-Loop rule: a fixed, configured
 * ceiling, never an unconditional retry loop).
 *
 * The retryable set has two origins:
 * - 429/420 (eve-020): ESI's own already-recognized "error-limited" statuses, smoothing the
 *   live-observed burst of transient 429s on getSellOrders at sync start.
 * - 520/502/503/504 (eve-021 FIX B): live production evidence (a real 19000-type_id sync, 1168
 *   failures) found HTTP 520 (Cloudflare "Unknown Error") as the SINGLE LARGEST failure category
 *   - 331/1168 (28%) - a well-documented transient edge/gateway glitch, not an application-level
 *   error. 502/503/504 are the same class of transient "upstream temporarily unavailable" gateway
 *   error and are treated the same way. 500 and 400 were deliberately left OUT of this broadened
 *   set: the same live run showed too little evidence to call them transient (400 looked
 *   distinct/malformed-request-like; 500 had only 1 occurrence) - retrying them would be an
 *   unjustified guess, not a fact-backed fix, so they still fail on the first attempt exactly as
 *   before.
 * - A request timeout (eve-035): live evidence - one 10 s HttpTimeoutException on a single
 *   /markets/groups/{id}/ call failed a whole ~2,100-call market-group tree build (2026-12-16),
 *   and 54 history-call timeouts failed the 2026-12-14 Jita sync. A timeout carries no HTTP
 *   status at all, so it is recognized by its cause, not by statusCode.
 *
 * HIGH-1 code-review fix: {@code call} is a {@link Call}, not a plain {@code Supplier},
 * specifically so MarketItemSyncRunner can put its EsiRateLimiter.awaitErrorBudget()/
 * EsiOrderRateLimiter.acquire() gating (both declare {@code throws InterruptedException})
 * INSIDE the retried lambda. Gating only the FIRST attempt (the original design) let a retried
 * attempt fire straight into a budget/Retry-After window the failed attempt had JUST recorded -
 * undermining the very guarantee this class exists to provide. With gating inside the lambda,
 * every attempt - including every retry - passes through the same limiter checks as the first.
 * callRetryBackoffMillis is then a FLOOR beneath whatever real wait the limiters themselves
 * enforce, not the only wait.
 */
class EsiCallRetrier {

    private static final int ESI_TOO_MANY_REQUESTS_STATUS = 429;
    private static final int ESI_ERROR_LIMITED_STATUS = 420;
    // eve-021 FIX B: confirmed-transient gateway/edge errors (see class Javadoc for the live
    // evidence) - deliberately NOT including 500/400, which lack that evidence.
    private static final int ESI_UNKNOWN_ERROR_STATUS = 520;
    private static final int ESI_BAD_GATEWAY_STATUS = 502;
    private static final int ESI_SERVICE_UNAVAILABLE_STATUS = 503;
    private static final int ESI_GATEWAY_TIMEOUT_STATUS = 504;

    private final EsiProperties.Concurrency concurrency;

    EsiCallRetrier(EsiProperties.Concurrency concurrency) {
        this.concurrency = concurrency;
    }

    /** A single ESI call attempt, including whatever rate-limiter gating the caller puts in
     * front of the actual HTTP call - unlike {@code java.util.function.Supplier}, declares
     * {@code throws InterruptedException} so that gating can live inside the lambda. */
    @FunctionalInterface
    interface Call<T> {
        EsiResponse<T> get() throws InterruptedException;
    }

    /**
     * Calls {@code call}, retrying up to {@code concurrency.getMaxCallRetries()} additional
     * times when it fails with a retryable EsiClientException. {@code onRetryableFailure} is
     * invoked once per retried (non-final) failed attempt, so the caller can still record that
     * attempt's rate-limit headers (Critical-1 discipline) before backing off and retrying - the
     * FINAL attempt's outcome (success, or the exhausted failure) is returned/thrown normally,
     * for the existing caller-side header recording to handle exactly as it does today, so every
     * attempt ends up with its headers recorded without the last one being recorded twice.
     * EsiRateLimitExhaustedException (unchecked) and InterruptedException from {@code call}'s own
     * gating propagate immediately, uncaught here - they are not themselves retryable failures.
     */
    <T> EsiResponse<T> call(Call<T> call, Consumer<EsiClientException> onRetryableFailure) throws InterruptedException {
        int totalAttempts = concurrency.getMaxCallRetries() + 1;
        for (int attempt = 1; attempt < totalAttempts; attempt++) {
            try {
                return call.get();
            } catch (EsiClientException e) {
                if (!isRetryable(e)) {
                    throw e;
                }
                onRetryableFailure.accept(e);
                // Floor beneath the real wait the next attempt's own gating (inside call.get())
                // enforces - see the class Javadoc's HIGH-1 note.
                Thread.sleep(concurrency.getCallRetryBackoffMillis());
            }
        }
        return call.get();
    }

    private boolean isRetryable(EsiClientException e) {
        // HttpConnectTimeoutException is a subclass, so a connect timeout counts too.
        if (e.getCause() instanceof HttpTimeoutException) {
            return true;
        }
        Integer statusCode = e.getStatusCode();
        if (statusCode == null) {
            return false;
        }
        return statusCode == ESI_TOO_MANY_REQUESTS_STATUS
                || statusCode == ESI_ERROR_LIMITED_STATUS
                || statusCode == ESI_UNKNOWN_ERROR_STATUS
                || statusCode == ESI_BAD_GATEWAY_STATUS
                || statusCode == ESI_SERVICE_UNAVAILABLE_STATUS
                || statusCode == ESI_GATEWAY_TIMEOUT_STATUS;
    }
}
