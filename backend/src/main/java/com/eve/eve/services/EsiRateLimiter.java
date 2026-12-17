package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounds the number of concurrent in-flight per-type_id ESI pulls (via a Semaphore sized from
 * configuration) and dynamically backs off new acquisitions when ESI's real X-Esi-Error-Limit-Remain
 * feedback reports a low error budget, instead of relying solely on a fixed guessed cap.
 *
 * Tracks the latest ESI error-limit reading as a single timestamped snapshot
 * ({@link ErrorBudgetReading}) rather than a bare counter, which fixes two bugs a third-round
 * review found live:
 * <ul>
 *   <li>HIGH-3 (staleness race): {@link #recordRateLimitHeaders} is no longer last-writer-wins -
 *       within what is still the SAME reset window, only a reading that is at least as
 *       constrained (lower remain) is allowed to replace the tracked one, so a slower response
 *       carrying a stale, higher remain can never undo a fresher, lower one from another thread.
 *       Once that window has actually elapsed, staleness is detected and a fresh reading is
 *       allowed through again - the ratchet is per-window, not permanent.</li>
 *   <li>HIGH-4 (fixed small bounded wait unrelated to the real reset time): when the tracked
 *       reading carries a known reset window (X-Esi-Error-Limit-Reset), {@link #awaitErrorBudget}
 *       pauses for that actual documented duration (capped by maxErrorBudgetWaitMillis - see the
 *       Anti-Unbounded-Loop rule) and then resumes normally, instead of exhausting an unrelated
 *       small bounded wait and permanently failing the rest of a multi-hour sync. The old
 *       fail-fast-after-a-short-wait behavior is kept ONLY for the case where no reset window was
 *       ever reported at all, since there is then no documented recovery time to safely wait for.</li>
 * </ul>
 *
 * {@link #awaitErrorBudget()} is deliberately public and separate from {@link #acquire()} (which
 * calls it once before taking its semaphore permit): MarketItemSyncRunner calls it again before
 * EVERY individual ESI HTTP call within a single type_id's pull (HIGH-3's other fix) - not just
 * once per type_id - since a type_id pull makes 4 ESI calls and the concurrency cap alone could
 * previously let dozens of calls already past their one-time check land after a low reading was
 * observed.
 */
public class EsiRateLimiter {

    private final Semaphore semaphore;
    private final int errorLimitRemainThreshold;
    private final long backoffPauseMillis;
    private final int maxBackoffIterations;
    private final long maxErrorBudgetWaitMillis;
    private final AtomicReference<ErrorBudgetReading> errorBudget =
            new AtomicReference<>(new ErrorBudgetReading(Integer.MAX_VALUE, 0, System.nanoTime()));

    public EsiRateLimiter(EsiProperties.Concurrency concurrency) {
        this.semaphore = new Semaphore(concurrency.getMaxConcurrentTypeIdPulls());
        this.errorLimitRemainThreshold = concurrency.getErrorLimitRemainThreshold();
        this.backoffPauseMillis = concurrency.getBackoffPauseMillis();
        this.maxBackoffIterations = concurrency.getMaxBackoffIterations();
        this.maxErrorBudgetWaitMillis = concurrency.getMaxErrorBudgetWaitMillis();
    }

    /**
     * Blocks (bounded) while the last-recorded error budget is below threshold, then blocks until
     * a concurrency permit is available. Call {@link #release()} exactly once per successful
     * acquire() - a call that throws (either InterruptedException or
     * EsiRateLimitExhaustedException) never took a permit, so it must NOT be followed by
     * release().
     *
     * @throws EsiRateLimitExhaustedException if the error budget is still below threshold after
     *                                         the bounded wait AND no reset window was reported
     */
    public void acquire() throws InterruptedException {
        awaitErrorBudget();
        semaphore.acquire();
    }

    public void release() {
        semaphore.release();
    }

    /**
     * Blocks (bounded) while the last-recorded error budget is below threshold. Does NOT touch
     * the concurrency semaphore - safe to call multiple times per type_id pull, once before each
     * individual ESI HTTP call, closing the HIGH-3 gap where only the first of a type_id's 4 calls
     * was ever gated.
     *
     * @throws EsiRateLimitExhaustedException if the error budget is still below threshold after
     *                                         the bounded wait AND no reset window was reported
     */
    public void awaitErrorBudget() throws InterruptedException {
        ErrorBudgetReading initial = errorBudget.get();
        if (initial.remain() >= errorLimitRemainThreshold) {
            return;
        }
        boolean knownResetWindow = initial.resetSeconds() > 0;
        long deadlineNanos = knownResetWindow
                ? initial.recordedAtNanos() + Math.min(
                        TimeUnit.SECONDS.toNanos(initial.resetSeconds()),
                        TimeUnit.MILLISECONDS.toNanos(maxErrorBudgetWaitMillis))
                : initial.recordedAtNanos() + maxBackoffIterations * TimeUnit.MILLISECONDS.toNanos(backoffPauseMillis);

        while (errorBudget.get().remain() < errorLimitRemainThreshold && System.nanoTime() < deadlineNanos) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            long sleepMillis = Math.min(backoffPauseMillis, Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            Thread.sleep(sleepMillis);
        }

        if (errorBudget.get().remain() < errorLimitRemainThreshold) {
            if (knownResetWindow) {
                // ESI's own documented reset time has now passed - resume (HIGH-4 fix) instead of
                // permanently failing the rest of a multi-hour sync. We resume because ESI's own
                // timer says so, not as a blind guess (Anti-Fallback rule: this is a principled
                // decision grounded in the server's own feedback, not a hidden fallback).
                return;
            }
            throw new EsiRateLimitExhaustedException("ESI error budget still below threshold ("
                    + errorBudget.get().remain() + " < " + errorLimitRemainThreshold + ") after "
                    + maxBackoffIterations + " backoff wait(s), and no reset window was reported");
        }
    }

    /**
     * Records the latest ESI rate-limit feedback. Called after EVERY ESI HTTP response - success
     * or failure (Critical-1 fix: callers must extract this from EsiClientException on a non-2xx
     * response too, since that's exactly when the error budget actually decrements) - so the next
     * awaitErrorBudget()/acquire() reacts to the freshest known error budget.
     */
    public void recordRateLimitHeaders(EsiRateLimitHeaders headers) {
        if (headers == null || headers.remain() == null) {
            return;
        }
        int resetSeconds = headers.resetSeconds() != null ? headers.resetSeconds() : 0;
        long now = System.nanoTime();
        ErrorBudgetReading incoming = new ErrorBudgetReading(headers.remain(), resetSeconds, now);
        errorBudget.updateAndGet(current -> shouldReplace(current, incoming, now) ? incoming : current);
    }

    private boolean shouldReplace(ErrorBudgetReading current, ErrorBudgetReading incoming, long now) {
        if (current.resetSeconds() <= 0) {
            // No known reset window for the currently tracked reading, so there is no staleness
            // signal to protect against (the ratchet below relies on ESI's error budget being
            // monotonically non-increasing WITHIN a known window) - the latest-arriving reading
            // simply wins, same as before this fix.
            return true;
        }
        boolean currentWindowExpired = now - current.recordedAtNanos() >= TimeUnit.SECONDS.toNanos(current.resetSeconds());
        return incoming.remain() <= current.remain() || currentWindowExpired;
    }

    private record ErrorBudgetReading(int remain, int resetSeconds, long recordedAtNanos) {
    }
}
