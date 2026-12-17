package com.eve.eve.services;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real EsiOrderRateLimiter (no mocking - Anti-Mock rule: this IS the unit under
 * test) under genuine timing and thread contention. Critical-2 fix: ESI's market-order route
 * (buy/sell order calls) is governed by a completely separate token-bucket-style budget from the
 * X-Esi-Error-Limit-* error budget tracked by EsiRateLimiter - live verification found
 * x-ratelimit-group: market-order, x-ratelimit-limit: 12000/15m on that route, with no
 * X-Esi-Error-Limit-* headers at all. A fixed-window local counter is the authoritative throttle
 * here (no background scheduler thread needed, unlike a true token bucket with periodic refill),
 * layered with Retry-After support for defense in depth.
 */
class EsiOrderRateLimiterTest {

    @Test
    void acquire_proceedsImmediately_whenWindowHasCapacity() throws InterruptedException {
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(5, 10_000);

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void acquire_blocksUntilTheWindowRollsOver_onceTheLimitIsReached() throws InterruptedException {
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(2, 200);
        limiter.acquire();
        limiter.acquire(); // window now exhausted (2/2)

        long start = System.currentTimeMillis();
        limiter.acquire(); // must block until the 200ms window rolls over
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(150);
        assertThat(elapsed).isLessThan(2000);
    }

    @Test
    void acquire_neverAdmitsMoreThanTheConfiguredLimitWithinASingleWindow_underConcurrentLoad()
            throws InterruptedException {
        int limit = 3;
        long windowMillis = 200;
        int totalAcquires = 9; // 3 windows' worth, needs >= 2 window rollovers to drain
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(limit, windowMillis);
        ExecutorService pool = Executors.newFixedThreadPool(totalAcquires);
        CountDownLatch done = new CountDownLatch(totalAcquires);
        AtomicInteger exceptions = new AtomicInteger(0);

        long start = System.currentTimeMillis();
        for (int i = 0; i < totalAcquires; i++) {
            pool.submit(() -> {
                try {
                    limiter.acquire();
                } catch (InterruptedException e) {
                    exceptions.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        long elapsed = System.currentTimeMillis() - start;
        pool.shutdown();

        assertThat(exceptions.get()).isZero();
        // Both bounds matter: the lower bound proves real pacing occurred (9 calls at 3/window
        // genuinely needed >=2 rollovers), the upper bound proves it's finite (Anti-Unbounded-Loop
        // rule), not a block that could run forever.
        assertThat(elapsed).isGreaterThanOrEqualTo((long) (windowMillis * 1.5));
        assertThat(elapsed).isLessThan(5000);
    }

    @Test
    void recordRateLimitHeaders_doesNothing_whenHeadersAreNullOrRetryAfterIsNull() throws InterruptedException {
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(5, 10_000);
        limiter.recordRateLimitHeaders(null);
        limiter.recordRateLimitHeaders(new EsiOrderRateLimitHeaders(2, 12000, null));

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void acquire_pausesUntilRetryAfterElapses_regardlessOfRemainingWindowCapacity() throws InterruptedException {
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(1000, 60_000); // plenty of capacity
        limiter.recordRateLimitHeaders(new EsiOrderRateLimitHeaders(null, null, 1));

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
        assertThat(elapsed).isLessThan(3000);
    }

    @Test
    void recordRateLimitHeaders_neverShortensAnAlreadyLongerRetryAfterPause() throws InterruptedException {
        EsiOrderRateLimiter limiter = new EsiOrderRateLimiter(1000, 60_000);
        limiter.recordRateLimitHeaders(new EsiOrderRateLimitHeaders(null, null, 2));
        limiter.recordRateLimitHeaders(new EsiOrderRateLimitHeaders(null, null, 1)); // shorter, must not win

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(1900);
        assertThat(elapsed).isLessThan(4000);
    }
}
