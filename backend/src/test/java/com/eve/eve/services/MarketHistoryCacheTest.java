package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class MarketHistoryCacheTest {

    private static final Instant NOW = Instant.parse("2026-12-17T09:00:00Z");
    private final MarketHistoryCache cache = new MarketHistoryCache(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void lookup_returnsTheStoredEntry_untilItsExpires() {
        HistoryDetail latest = new HistoryDetail();
        cache.store(10000002, 34, latest, NOW.plusSeconds(60));

        assertThat(cache.lookup(10000002, 34)).containsSame(latest);
    }

    @Test
    void lookup_isEmpty_onceExpiresHasPassed_orIsExactlyNow() {
        cache.store(10000002, 34, new HistoryDetail(), NOW.minusSeconds(1));
        cache.store(10000002, 35, new HistoryDetail(), NOW);

        assertThat(cache.lookup(10000002, 34)).isEmpty();
        assertThat(cache.lookup(10000002, 35)).isEmpty();
    }

    @Test
    void lookup_isKeyedByRegionAndTypeId() {
        cache.store(10000002, 34, new HistoryDetail(), NOW.plusSeconds(60));

        assertThat(cache.lookup(10000043, 34)).isEmpty();
        assertThat(cache.lookup(10000002, 35)).isEmpty();
    }

    @Test
    void store_ignoresAResponseWithoutExpires() {
        cache.store(10000002, 34, new HistoryDetail(), null);

        assertThat(cache.lookup(10000002, 34)).isEmpty();
    }
}
