package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.SyncTriggerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * eve-034 sync speedup (plans/designs/2026-12-14-eve-034-sync-speedup.md), four times a day since
 * eve-040: on each run, every
 * configured hub is synced one after another (Jita, Amarr, Dodixie, Rens, Hek - configured
 * order), each through the SAME single-flight guard as POST /market/sync (so a scheduled and a
 * manual run can never overlap) and each as its own guarded run with its own SyncRun row.
 *
 * The scheduler waits for the previous sync - including a manual one already running when the
 * cron fires - to finish before starting the next hub, instead of letting TryStartSync's
 * "already running" answer silently drop a hub for the day. Both waits are bounded by the
 * configured max sync duration (Anti-Unbounded-Loop rule): a hub that still can't start after
 * that is logged as skipped and the chain moves on.
 */
@Configuration
@EnableScheduling
public class SchedulingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SchedulingConfiguration.class);
    private static final long DEFAULT_POLL_INTERVAL_MILLIS = 5000;
    // Headroom on top of maxSyncDurationMillis for MarketItemSyncRunner's own timeout handling
    // (shutdownNow + grace period) and SyncRun bookkeeping to complete after its deadline.
    private static final long WAIT_MARGIN_MILLIS = 60_000;

    private final ManageMarketInformationService manageMarketInformationService;
    private final EsiProperties esiProperties;
    private final long pollIntervalMillis;

    @Autowired
    public SchedulingConfiguration(ManageMarketInformationService manageMarketInformationService, EsiProperties esiProperties) {
        this(manageMarketInformationService, esiProperties, DEFAULT_POLL_INTERVAL_MILLIS);
    }

    // Package-private test seam: lets SchedulingConfigurationTest poll every millisecond instead
    // of every 5 seconds.
    SchedulingConfiguration(ManageMarketInformationService manageMarketInformationService, EsiProperties esiProperties,
                            long pollIntervalMillis) {
        this.manageMarketInformationService = manageMarketInformationService;
        this.esiProperties = esiProperties;
        this.pollIntervalMillis = pollIntervalMillis;
    }

    // eve-040: four times a day, 00:00 / 06:00 / 12:00 / 18:00 UTC (EVE time), all hubs one after
    // another. ESI's history turns over at the 11:05 UTC downtime, so the 12:00 run fetches fresh
    // history; the other runs reuse it from MarketHistoryCache (eve-039) and mainly refresh prices.
    @Scheduled(cron = "0 0 0,6,12,18 * * *", zone = "UTC")
    public void startJob() {
        long maxWaitMillis = esiProperties.getConcurrency().getMaxSyncDurationMillis() + WAIT_MARGIN_MILLIS;
        try {
            for (EsiProperties.Hub hub : esiProperties.getHubs()) {
                if (!startWhenIdle(hub, maxWaitMillis)) {
                    log.error("Scheduled sync skipped hub {}: another sync was still running after {}ms",
                            hub.getSlug(), maxWaitMillis);
                    continue;
                }
                log.info("Scheduled sync started for hub {}", hub.getSlug());
                if (!awaitIdle(maxWaitMillis)) {
                    log.error("Scheduled sync for hub {} still running after {}ms - moving on to the next hub",
                            hub.getSlug(), maxWaitMillis);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Scheduled multi-hub sync interrupted (application shutting down?) - remaining hubs not started");
        }
    }

    private boolean startWhenIdle(EsiProperties.Hub hub, long maxWaitMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMillis;
        while (true) {
            if (manageMarketInformationService.TryStartSync(hub.getSlug(), SyncTriggerType.SCHEDULED)) {
                return true;
            }
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            Thread.sleep(pollIntervalMillis);
        }
    }

    private boolean awaitIdle(long maxWaitMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMillis;
        while (manageMarketInformationService.GetSyncStatus().isRunning()) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            Thread.sleep(pollIntervalMillis);
        }
        return true;
    }
}
