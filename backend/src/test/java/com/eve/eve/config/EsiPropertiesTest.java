package com.eve.eve.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies real Spring @ConfigurationProperties binding (not a plain POJO test with setters) for
 * EsiProperties, using a lightweight ApplicationContextRunner instead of a full @SpringBootTest -
 * no mocking needed since this exercises Spring's real property-binding mechanics.
 */
class EsiPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @EnableConfigurationProperties(EsiProperties.class)
    static class TestConfig {
    }

    @Test
    void userAgent_bindsTheConfiguredValue_andFallsBackToTheDefaultWhenBlank() {
        contextRunner.withPropertyValues("esi.user-agent=MyApp/2.0 (+https://example.org)")
                .run(context -> assertThat(context.getBean(EsiProperties.class).getUserAgent())
                        .isEqualTo("MyApp/2.0 (+https://example.org)"));
        contextRunner.withPropertyValues("esi.user-agent=  ")
                .run(context -> assertThat(context.getBean(EsiProperties.class).getUserAgent())
                        .isEqualTo("EveMarketService"));
    }

    @Test
    void bindsDefaultValues_whenNoPropertiesConfigured() {
        contextRunner.run(context -> {
            EsiProperties properties = context.getBean(EsiProperties.class);
            assertThat(properties.getBaseUrl()).isEqualTo("https://esi.evetech.net");
            assertThat(properties.getUserAgent()).isEqualTo("EveMarketService");
            assertThat(properties.getHubs()).hasSize(5);
            assertThat(properties.findHubBySlug("jita")).isPresent();
            assertThat(properties.findHubBySlug("jita").get().getDisplayName()).isEqualTo("Jita");
            assertThat(properties.findHubBySlug("jita").get().getStationId()).isEqualTo(60003760L);
            assertThat(properties.findHubBySlug("jita").get().getRegionId()).isEqualTo(10000002);
            assertThat(properties.findHubBySlug("unknown")).isEmpty();
            assertThat(properties.getConcurrency().getMaxConcurrentTypeIdPulls()).isEqualTo(20);
            assertThat(properties.getConcurrency().getErrorLimitRemainThreshold()).isEqualTo(5);
            assertThat(properties.getConcurrency().getBackoffPauseMillis()).isEqualTo(1000L);
            assertThat(properties.getConcurrency().getMaxBackoffIterations()).isEqualTo(10);
            assertThat(properties.getConnectTimeoutMillis()).isEqualTo(5000L);
            assertThat(properties.getRequestTimeoutMillis()).isEqualTo(10000L);
            assertThat(properties.getConcurrency().getMaxSyncDurationMillis()).isEqualTo(7_200_000L);
            assertThat(properties.getConcurrency().getDefaultErrorLimitResetSeconds()).isEqualTo(60);
            assertThat(properties.getConcurrency().getMaxErrorBudgetWaitMillis()).isEqualTo(120_000L);
            assertThat(properties.getConcurrency().getMaxCallRetries()).isEqualTo(3);
            assertThat(properties.getConcurrency().getCallRetryBackoffMillis()).isEqualTo(1000L);
            // eve-034 sync speedup: 12000 TOKENS / 2 tokens per 2xx = 6000 requests per window.
            assertThat(properties.getOrderRateLimit().getLimit()).isEqualTo(6000);
            assertThat(properties.getOrderRateLimit().getWindowMillis()).isEqualTo(900_000L);
            assertThat(properties.getUniverse().isSeedEnabled()).isTrue();
        });
    }

    @Test
    void bindsConfiguredValues_whenPropertiesProvided() {
        contextRunner.withPropertyValues(
                "esi.base-url=https://example.test",
                "esi.hubs[0].slug=testhub",
                "esi.hubs[0].display-name=Test Hub",
                "esi.hubs[0].station-id=12345",
                "esi.hubs[0].region-id=99",
                "esi.connect-timeout-millis=1500",
                "esi.request-timeout-millis=3000",
                "esi.concurrency.max-concurrent-type-id-pulls=3",
                "esi.concurrency.error-limit-remain-threshold=7",
                "esi.concurrency.backoff-pause-millis=250",
                "esi.concurrency.max-backoff-iterations=4",
                "esi.concurrency.max-sync-duration-millis=60000",
                "esi.concurrency.default-error-limit-reset-seconds=30",
                "esi.concurrency.max-error-budget-wait-millis=45000",
                "esi.concurrency.max-call-retries=5",
                "esi.concurrency.call-retry-backoff-millis=2000",
                "esi.order-rate-limit.limit=500",
                "esi.order-rate-limit.window-millis=60000",
                "esi.universe.seed-enabled=false"
        ).run(context -> {
            EsiProperties properties = context.getBean(EsiProperties.class);
            assertThat(properties.getBaseUrl()).isEqualTo("https://example.test");
            assertThat(properties.getHubs()).hasSize(1);
            assertThat(properties.findHubBySlug("testhub")).isPresent();
            assertThat(properties.findHubBySlug("testhub").get().getDisplayName()).isEqualTo("Test Hub");
            assertThat(properties.findHubBySlug("testhub").get().getStationId()).isEqualTo(12345L);
            assertThat(properties.findHubBySlug("testhub").get().getRegionId()).isEqualTo(99);
            assertThat(properties.getConnectTimeoutMillis()).isEqualTo(1500L);
            assertThat(properties.getRequestTimeoutMillis()).isEqualTo(3000L);
            assertThat(properties.getConcurrency().getMaxConcurrentTypeIdPulls()).isEqualTo(3);
            assertThat(properties.getConcurrency().getErrorLimitRemainThreshold()).isEqualTo(7);
            assertThat(properties.getConcurrency().getBackoffPauseMillis()).isEqualTo(250L);
            assertThat(properties.getConcurrency().getMaxBackoffIterations()).isEqualTo(4);
            assertThat(properties.getConcurrency().getMaxSyncDurationMillis()).isEqualTo(60000L);
            assertThat(properties.getConcurrency().getDefaultErrorLimitResetSeconds()).isEqualTo(30);
            assertThat(properties.getConcurrency().getMaxErrorBudgetWaitMillis()).isEqualTo(45000L);
            assertThat(properties.getConcurrency().getMaxCallRetries()).isEqualTo(5);
            assertThat(properties.getConcurrency().getCallRetryBackoffMillis()).isEqualTo(2000L);
            assertThat(properties.getOrderRateLimit().getLimit()).isEqualTo(500);
            assertThat(properties.getOrderRateLimit().getWindowMillis()).isEqualTo(60000L);
            assertThat(properties.getUniverse().isSeedEnabled()).isFalse();
        });
    }
}
