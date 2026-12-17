package com.eve.eve.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * eve-035: builds the market group tree in the background as soon as the app is up.
 *
 * MarketGroupService builds it with ~2,100 ESI calls (~4 minutes) on first use and then caches it
 * for 24h. Without this, the first visit to the Market page after every restart would sit on
 * that build. A visitor who arrives while the warm-up is still running simply waits for the same
 * build (getGroupTree is synchronized), it is never started twice.
 *
 * Disabled in tests via market.groups.warm-on-startup=false, so a @SpringBootTest context never
 * calls the real ESI.
 */
@Component
public class MarketGroupTreeWarmer {

    private static final Logger log = LoggerFactory.getLogger(MarketGroupTreeWarmer.class);

    private final MarketGroupService marketGroupService;
    private final boolean enabled;

    public MarketGroupTreeWarmer(MarketGroupService marketGroupService,
                                 @Value("${market.groups.warm-on-startup:true}") boolean enabled) {
        this.marketGroupService = marketGroupService;
        this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!enabled) {
            log.info("Market group tree warm-up disabled via config - skipping");
            return;
        }
        Thread thread = new Thread(this::warm, "market-group-tree-warmup");
        thread.setDaemon(true);
        thread.start();
    }

    void warm() {
        long startedAt = System.currentTimeMillis();
        try {
            int roots = marketGroupService.getGroupTree().size();
            log.info("Market group tree warmed up: {} root group(s) in {} ms", roots, System.currentTimeMillis() - startedAt);
        } catch (RuntimeException e) {
            // Not fatal: the next GET /market/groups retries the build.
            log.error("Market group tree warm-up failed - the first Market page visit will rebuild it", e);
        }
    }
}
