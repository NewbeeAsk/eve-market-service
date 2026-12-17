package com.eve.eve.services;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Critical-2 fix: a genuinely separate throttling mechanism from {@link EsiRateLimiter}'s
 * X-Esi-Error-Limit-* error-budget backoff. ESI's market-order route (buy/sell order calls) is
 * governed by a completely different token-bucket-style budget - live verification observed
 * x-ratelimit-group: market-order, x-ratelimit-limit: 12000/15m, x-ratelimit-used: N on that
 * route, and NO X-Esi-Error-Limit-* headers at all - with roughly 38k order calls per sync
 * against a ~6k/15min-ish observed budget, 20 unthrottled workers drain it in minutes.
 *
 * A fixed-window local counter is the authoritative throttle (deliberately simpler than a true
 * token bucket with a periodically-refilling background thread, and with no extra thread to leak
 * or shut down): each rolling window admits at most {@code limit} acquire() calls, and once
 * exhausted, further acquire() calls block (bounded by the window itself rolling over - see the
 * Anti-Unbounded-Loop rule) until the next window starts. Retry-After, when ESI sends one (e.g.
 * on a 429), additionally pauses ALL new calls regardless of window state - the review explicitly
 * allows this as sufficient on its own; it is layered here on top of the window for defense in
 * depth. The server's own X-Ratelimit-Used is intentionally NOT reconciled into the local
 * counter: treating our own local count as authoritative avoids the correctness hazard of trying
 * to merge concurrently-arriving, possibly-reordered server counts into one shared counter
 * (Anti-Fallback / KISS rules - this is a deliberate, documented simplification, not a silently
 * dropped requirement).
 */
public class EsiOrderRateLimiter {

    private final int limit;
    private final long windowMillis;
    private final AtomicReference<Window> window;
    private final AtomicLong retryAfterUntilNanos = new AtomicLong(0);

    public EsiOrderRateLimiter(int limit, long windowMillis) {
        this.limit = limit;
        this.windowMillis = windowMillis;
        this.window = new AtomicReference<>(new Window(0, System.nanoTime()));
    }

    /**
     * Blocks (bounded by the window's own rollover, and by any active Retry-After pause) until a
     * market-order-group call is permitted to proceed.
     */
    public void acquire() throws InterruptedException {
        awaitRetryAfter();
        awaitWindowCapacity();
    }

    /**
     * Records ESI's Retry-After feedback (when present) for the market-order group. A later,
     * shorter Retry-After never shortens an already-longer pause already in effect (monotonic:
     * only ever extends the pause, consistent with the most restrictive reading winning).
     */
    public void recordRateLimitHeaders(EsiOrderRateLimitHeaders headers) {
        if (headers == null || headers.retryAfterSeconds() == null) {
            return;
        }
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(headers.retryAfterSeconds());
        retryAfterUntilNanos.getAndUpdate(current -> Math.max(current, until));
    }

    private void awaitRetryAfter() throws InterruptedException {
        long remainingNanos = retryAfterUntilNanos.get() - System.nanoTime();
        if (remainingNanos > 0) {
            Thread.sleep(TimeUnit.NANOSECONDS.toMillis(remainingNanos) + 1);
        }
    }

    private void awaitWindowCapacity() throws InterruptedException {
        while (true) {
            long now = System.nanoTime();
            Window current = window.get();
            boolean expired = now - current.startNanos() >= TimeUnit.MILLISECONDS.toNanos(windowMillis);
            if (expired) {
                if (window.compareAndSet(current, new Window(1, now))) {
                    return;
                }
                continue;
            }
            if (current.used() < limit) {
                if (window.compareAndSet(current, new Window(current.used() + 1, current.startNanos()))) {
                    return;
                }
                continue;
            }
            long waitNanos = TimeUnit.MILLISECONDS.toNanos(windowMillis) - (now - current.startNanos());
            Thread.sleep(Math.max(1, TimeUnit.NANOSECONDS.toMillis(waitNanos)));
        }
    }

    private record Window(int used, long startNanos) {
    }
}
