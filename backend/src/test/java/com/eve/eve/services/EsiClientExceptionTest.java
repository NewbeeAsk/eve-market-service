package com.eve.eve.services;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises EsiClientException's new fields (Critical-1 fix): a non-2xx ESI response's status
 * code and BOTH rate-limit header families must travel with the exception instead of being
 * dropped at the throw site, since the error-limit headers are only meaningfully decremented on
 * error responses in the first place.
 */
class EsiClientExceptionTest {

    @Test
    void twoArgConstructor_leavesStatusCodeAndHeaders_null() {
        RuntimeException cause = new RuntimeException("boom");
        EsiClientException exception = new EsiClientException("message", cause);

        assertThat(exception.getMessage()).isEqualTo("message");
        assertThat(exception.getCause()).isSameAs(cause);
        assertThat(exception.getStatusCode()).isNull();
        assertThat(exception.getRateLimitHeaders()).isNull();
        assertThat(exception.getOrderRateLimitHeaders()).isNull();
    }

    @Test
    void fiveArgConstructor_carriesStatusCodeAndBothHeaderFamilies() {
        EsiRateLimitHeaders errorLimitHeaders = new EsiRateLimitHeaders(99, 45);
        EsiOrderRateLimitHeaders orderHeaders = new EsiOrderRateLimitHeaders(2, 12000, null);

        EsiClientException exception = new EsiClientException(
                "failed", null, 404, errorLimitHeaders, orderHeaders);

        assertThat(exception.getStatusCode()).isEqualTo(404);
        assertThat(exception.getRateLimitHeaders()).isSameAs(errorLimitHeaders);
        assertThat(exception.getOrderRateLimitHeaders()).isSameAs(orderHeaders);
    }
}
