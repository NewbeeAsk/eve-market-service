package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * eve-039: keeps the one history entry the sync uses (the latest daily candle) per
 * (region, type_id) until ESI's own Expires for that response - for market history, the next
 * downtime (~11:05 UTC). ESI publishes history once a day, so a second sync of the same hub before
 * then would re-download identical data; this skips those calls. Prices are unaffected: they come
 * from the order book, which is fetched on every run.
 *
 * In memory only: the first sync after a restart fetches everything, exactly as before. A response
 * without an Expires is never cached (Anti-Fallback: no guessed lifetime). Bounded by the number of
 * traded type_ids per region (~40k entries in total), since an entry is only ever replaced.
 * Thread-safe: the sync's worker pool reads and writes it concurrently.
 */
public class MarketHistoryCache {

    private record Key(int regionId, int typeId) {
    }

    private record Entry(HistoryDetail latest, Instant expires) {
    }

    private final Map<Key, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    public MarketHistoryCache(Clock clock) {
        this.clock = clock;
    }

    /** The cached latest-day entry, if one was stored and its Expires has not passed yet. */
    public Optional<HistoryDetail> lookup(int regionId, int typeId) {
        Entry entry = entries.get(new Key(regionId, typeId));
        if (entry == null || !clock.instant().isBefore(entry.expires())) {
            return Optional.empty();
        }
        return Optional.of(entry.latest());
    }

    /** Stores the latest-day entry until {@code expires}; does nothing when expires is null. */
    public void store(int regionId, int typeId, HistoryDetail latest, Instant expires) {
        if (expires == null || latest == null) {
            return;
        }
        entries.put(new Key(regionId, typeId), new Entry(latest, expires));
    }
}
