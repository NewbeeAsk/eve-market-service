package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the real EsiRateLimiter (no mocking - Anti-Mock rule: this IS the unit under test)
 * under genuine thread contention, proving (a) the configured concurrency cap is never exceeded
 * under load and (b) acquire() backs off, with a provable bound, when fed low
 * X-Esi-Error-Limit-Remain readings instead of blocking forever (Anti-Unbounded-Loop rule).
 */
class EsiRateLimiterTest {

    private EsiProperties.Concurrency concurrencyConfig(int maxConcurrent, int errorLimitRemainThreshold,
                                                          long backoffPauseMillis, int maxBackoffIterations) {
        EsiProperties.Concurrency concurrency = new EsiProperties.Concurrency();
        concurrency.setMaxConcurrentTypeIdPulls(maxConcurrent);
        concurrency.setErrorLimitRemainThreshold(errorLimitRemainThreshold);
        concurrency.setBackoffPauseMillis(backoffPauseMillis);
        concurrency.setMaxBackoffIterations(maxBackoffIterations);
        return concurrency;
    }

    @Test
    void recordRateLimitHeaders_doesNothing_whenHeadersAreNull() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 1000, 10));
        limiter.recordRateLimitHeaders(null);

        limiter.acquire();

        limiter.release();
    }

    @Test
    void recordRateLimitHeaders_doesNothing_whenRemainIsNull() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 1000, 10));
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(null, 60));

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        limiter.release();
        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void acquire_proceedsWithoutWaiting_whenRemainEqualsThreshold() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 1000, 10));
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(5, 60));

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        limiter.release();
        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void acquire_neverExceedsConfiguredCap_underConcurrentLoad() throws InterruptedException {
        int cap = 3;
        int totalTasks = 30;
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(cap, 0, 10, 1));
        AtomicInteger current = new AtomicInteger(0);
        AtomicInteger peak = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(totalTasks);
        CountDownLatch done = new CountDownLatch(totalTasks);

        for (int i = 0; i < totalTasks; i++) {
            pool.submit(() -> {
                // Mirrors the production acquired-flag pattern (MarketItemSyncRunner): acquire()
                // can throw InterruptedException before taking a permit, so release() must only
                // run when it actually succeeded - an unconditional release() here would be the
                // same "release without acquire" bug the production fix exists to avoid.
                boolean acquired = false;
                try {
                    limiter.acquire();
                    acquired = true;
                    int inFlight = current.incrementAndGet();
                    peak.getAndUpdate(prev -> Math.max(prev, inFlight));
                    Thread.sleep(20);
                    current.decrementAndGet();
                } catch (InterruptedException ignored) {
                } finally {
                    if (acquired) {
                        limiter.release();
                    }
                    done.countDown();
                }
            });
        }

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();
        // Both bounds matter here too: > 1 proves genuine concurrent contention occurred (30
        // tasks racing for 3 permits), <= cap proves the cap was actually respected.
        assertThat(peak.get()).isGreaterThan(1);
        assertThat(peak.get()).isLessThanOrEqualTo(cap);
    }

    @Test
    void acquire_proceedsImmediately_whenNoRateLimitHeaderHasBeenRecordedYet() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 1000, 10));

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        limiter.release();
        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void acquire_waitsAtLeastOneBackoffPause_beforeSucceeding_whenBudgetRecoversInTime() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 200, 10));
        // Unknown reset window (resetSeconds=null) deliberately: a KNOWN window's ratchet (HIGH-3
        // fix) never lets a later higher reading win mid-window (that's not realistic ESI
        // behavior - the error budget only counts down within a window, never back up), so a
        // "recovers mid-wait" scenario is only meaningful for the unknown-window polling path.
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(1, null));
        // Recovers the budget partway through the bounded wait (well before all 10 iterations
        // are exhausted), so acquire() must wait at least one pause and then succeed normally -
        // distinct from the exhausted-budget case, which throws instead (see the "give up" test).
        Thread recoverer = new Thread(() -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
            }
            limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(100, 60));
        });
        recoverer.start();

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;

        limiter.release();
        recoverer.join();
        assertThat(elapsed).isGreaterThanOrEqualTo(180);
    }

    @Test
    void acquire_resumesWithoutFurtherWaiting_assoonAsHealthyHeaderIsRecorded_whenNoResetWindowWasKnown()
            throws InterruptedException {
        // Deliberately uses an unknown reset window (resetSeconds=null): a known-window "recovery"
        // mid-window isn't realistic ESI behavior (the error budget only counts down within a
        // window, never back up), which is exactly why recordRateLimitHeaders's new ratchet logic
        // (HIGH-3 fix) protects known windows from being overwritten by a later higher reading -
        // this test instead proves the unknown-window case still updates promptly, since there is
        // no staleness signal to protect against there.
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 5, 200, 50));
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(1, null));
        CountDownLatch acquired = new CountDownLatch(1);

        Thread waiter = new Thread(() -> {
            try {
                limiter.acquire();
                acquired.countDown();
            } catch (InterruptedException ignored) {
            }
        });
        waiter.start();
        Thread.sleep(50);
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(100, 60));

        assertThat(acquired.await(1, TimeUnit.SECONDS)).isTrue();
        limiter.release();
    }

    @Test
    void acquire_throwsAfterTheFullBoundedWait_whenNoResetWindowIsKnown_andBudgetStaysExhausted() {
        int maxBackoffIterations = 3;
        long backoffPauseMillis = 50;
        EsiRateLimiter limiter = new EsiRateLimiter(
                concurrencyConfig(5, 5, backoffPauseMillis, maxBackoffIterations));
        // Timed from BEFORE the reading is recorded, on the monotonic nanoTime clock: the limiter's
        // bounded wait runs from the reading's own nanoTime timestamp, so starting the stopwatch
        // after recordRateLimitHeaders (or on the coarse ~15 ms Windows currentTimeMillis clock)
        // could measure a few ms less than the real wait - flaky 147/148 < 150 failures.
        long start = System.nanoTime();
        // No reset window reported at all (resetSeconds null) - the ONLY case that may still fail
        // fast, since without a documented recovery time there is no safe moment to resume.
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(0, null));

        // Proceeding anyway once the local wait budget runs out (regardless of the real
        // ESI-reported error budget) is the thundering-herd pattern that risks an ESI ban, so
        // acquire() must fail the pull instead of silently letting the request through.
        assertThatThrownBy(limiter::acquire).isInstanceOf(EsiRateLimitExhaustedException.class);
        long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        long minExpectedWait = maxBackoffIterations * backoffPauseMillis;
        long maxExpectedWait = minExpectedWait + 500;
        // Both bounds matter: the lower bound proves acquire() actually performed the full
        // bounded wait (not an instant give-up), and the upper bound proves that wait is finite
        // (Anti-Unbounded-Loop rule), not a block that could run forever.
        assertThat(elapsed).isGreaterThanOrEqualTo(minExpectedWait);
        assertThat(elapsed).isLessThan(maxExpectedWait);
    }

    @Test
    void acquire_resumesInsteadOfThrowing_onceTheDocumentedResetWindowElapses_whenBudgetNeverRecoversOnItsOwn()
            throws InterruptedException {
        // HIGH-4 fix: once ESI itself reports a reset window (X-Esi-Error-Limit-Reset), acquire()
        // must pause until that documented moment and then resume normally - not fail-fast after
        // an unrelated small bounded wait, which used to permanently fail the rest of a
        // multi-hour sync even though ESI's own timer said recovery was seconds away.
        EsiProperties.Concurrency concurrency = concurrencyConfig(5, 5, 1000, 10);
        concurrency.setMaxErrorBudgetWaitMillis(5000);
        EsiRateLimiter limiter = new EsiRateLimiter(concurrency);
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(0, 1)); // ESI says: resets in 1s

        long start = System.currentTimeMillis();
        limiter.acquire(); // must NOT throw
        long elapsed = System.currentTimeMillis() - start;
        limiter.release();

        assertThat(elapsed).isGreaterThanOrEqualTo(900);
        assertThat(elapsed).isLessThan(3000);
    }

    @Test
    void acquire_capsTheWaitAtMaxErrorBudgetWaitMillis_evenWhenResetSecondsReportsAMuchLongerWindow()
            throws InterruptedException {
        // Anti-Unbounded-Loop rule applied to the HIGH-4 fix itself: a malformed or absurdly large
        // X-Esi-Error-Limit-Reset value must never be able to block a worker indefinitely.
        EsiProperties.Concurrency concurrency = concurrencyConfig(5, 5, 1000, 10);
        concurrency.setMaxErrorBudgetWaitMillis(100);
        EsiRateLimiter limiter = new EsiRateLimiter(concurrency);
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(0, 3600)); // claims a 1-hour reset

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;
        limiter.release();

        assertThat(elapsed).isLessThan(2000);
    }

    @Test
    void recordRateLimitHeaders_neverLetsAStaleHigherReading_overwriteAFresherLowerReading_withinTheSameResetWindow()
            throws InterruptedException {
        // HIGH-3 race fix: last-writer-wins used to let a slower response carrying a stale, higher
        // remain overwrite a fresher, lower one from another thread. The tracked value must only
        // ever move toward "more constrained" within a still-open reset window.
        EsiProperties.Concurrency concurrency = concurrencyConfig(5, 10, 1000, 10);
        concurrency.setMaxErrorBudgetWaitMillis(50);
        EsiRateLimiter limiter = new EsiRateLimiter(concurrency);
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(2, 60));  // fresh, low (constrained)
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(50, 60)); // stale, higher - must lose

        long start = System.currentTimeMillis();
        limiter.acquire(); // threshold=10 > 2: if the low reading correctly stuck, this must pause
        long elapsed = System.currentTimeMillis() - start;
        limiter.release();

        // Proves it entered the wait path (the stale remain=50 did NOT win); with maxErrorBudgetWaitMillis=50
        // it then resumes quickly, which is what keeps this test fast and still conclusive.
        assertThat(elapsed).isGreaterThanOrEqualTo(40);
    }

    @Test
    void recordRateLimitHeaders_allowsARecoveredReading_toReplaceTheOldLowOne_onceItsResetWindowHasElapsed()
            throws InterruptedException {
        // Companion to the ratchet test above: staleness must be detectable, not permanent - once
        // the OLD low reading's own reset window has genuinely passed, a fresh higher reading must
        // be allowed to take over immediately.
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(5, 10, 1000, 10));
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(2, 1)); // low remain, 1s window
        Thread.sleep(1100); // let that window elapse
        limiter.recordRateLimitHeaders(new EsiRateLimitHeaders(50, 60)); // fresh recovered reading

        long start = System.currentTimeMillis();
        limiter.acquire();
        long elapsed = System.currentTimeMillis() - start;
        limiter.release();

        assertThat(elapsed).isLessThan(100);
    }

    @Test
    void release_freesPermit_allowingAnotherAcquireToProceed() throws InterruptedException {
        EsiRateLimiter limiter = new EsiRateLimiter(concurrencyConfig(1, 0, 10, 1));
        limiter.acquire();
        CountDownLatch secondAcquired = new CountDownLatch(1);

        Thread secondAcquirer = new Thread(() -> {
            try {
                limiter.acquire();
                secondAcquired.countDown();
            } catch (InterruptedException ignored) {
            }
        });
        secondAcquirer.start();
        assertThat(secondAcquired.await(200, TimeUnit.MILLISECONDS)).isFalse();

        limiter.release();
        assertThat(secondAcquired.await(2, TimeUnit.SECONDS)).isTrue();
        limiter.release();
    }
}
