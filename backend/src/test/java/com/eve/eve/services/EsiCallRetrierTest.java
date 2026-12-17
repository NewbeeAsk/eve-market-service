package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import org.junit.jupiter.api.Test;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EsiCallRetrierTest {

    private static EsiCallRetrier retrier(int maxRetries) {
        EsiProperties.Concurrency concurrency = new EsiProperties.Concurrency();
        concurrency.setMaxCallRetries(maxRetries);
        concurrency.setCallRetryBackoffMillis(0);
        return new EsiCallRetrier(concurrency);
    }

    @Test
    void aRequestTimeout_isRetried_andTheNextSuccessIsReturned() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger retriedFailures = new AtomicInteger();

        EsiResponse<String> response = retrier(2).call(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new EsiClientException("ESI request failed for /x", new HttpTimeoutException("request timed out"));
            }
            return new EsiResponse<>("ok", null);
        }, e -> retriedFailures.incrementAndGet());

        assertThat(response.body()).isEqualTo("ok");
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(retriedFailures.get()).isEqualTo(1);
    }

    @Test
    void aConnectTimeout_isRetriedToo() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();

        retrier(1).call(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new EsiClientException("ESI request failed for /x", new HttpConnectTimeoutException("connect timed out"));
            }
            return new EsiResponse<>("ok", null);
        }, e -> { });

        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void timeoutsThatOutlastTheRetryBudget_stillFail() {
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> retrier(2).call(() -> {
            attempts.incrementAndGet();
            throw new EsiClientException("ESI request failed for /x", new HttpTimeoutException("request timed out"));
        }, e -> { })).isInstanceOf(EsiClientException.class);

        assertThat(attempts.get()).isEqualTo(3);
    }

    @Test
    void otherFailuresWithoutAStatus_areStillNotRetried() {
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> retrier(2).call(() -> {
            attempts.incrementAndGet();
            throw new EsiClientException("Failed to parse", new RuntimeException("bad json"));
        }, e -> { })).isInstanceOf(EsiClientException.class);

        assertThat(attempts.get()).isEqualTo(1);
    }
}
