package com.eve.eve.services;

import com.eve.eve.models.SyncRun;
import com.eve.eve.repositories.SyncRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Reconciles sync_run rows orphaned by a JVM that died while a sync was in flight (process
 * killed/crashed/redeployed mid-sync). Runs once per application startup via
 * ApplicationReadyEvent, which fires after the context is fully up - preferred over
 * ApplicationRunner/CommandLineRunner for that reason.
 *
 * Guarantee: any sync_run row with completedAt == null AND startedAt before this instance's
 * bootInstant (captured in the constructor, at singleton-construction time - before the web
 * server or the scheduler could possibly be live) must be orphaned from a previous JVM instance:
 * this instance's own syncRunning single-flight guard was false at that boot time, so nothing in
 * this instance could have started a sync before it. This is NOT the same as saying every
 * completedAt == null row is orphaned - in Spring Boot 3.1, Tomcat starts accepting HTTP
 * connections and @Scheduled tasks get registered during context refresh, both before
 * ApplicationReadyEvent fires, so a genuine sync can start moments before this reconciler runs.
 * A row started by THIS instance after boot, even one briefly visible as "running" right at
 * startup, is correctly excluded from reconciliation by the startedAt &lt; bootInstant filter.
 *
 * Deliberately NOT folded into ManageMarketInformationService: that class is already at this
 * project's ~300-line class guideline, and this reconciliation concern (startup-time cleanup) is
 * distinct enough from the sync-guard/history-persistence concern it already owns to justify its
 * own small component instead of pushing that class further over the limit.
 *
 * This is the startup-side fix; the shutdown-side race (the @PreDestroy path racing bean-factory
 * teardown when writing the completion row) is a separate, not-cleanly-fixable problem this
 * component does not attempt to address - see ManageMarketInformationService.shutdown().
 */
@Component
public class SyncRunReconciler {
    private static final Logger log = LoggerFactory.getLogger(SyncRunReconciler.class);

    private final SyncRunRepository syncRunRepository;
    private final Instant bootInstant;

    public SyncRunReconciler(SyncRunRepository syncRunRepository) {
        this.syncRunRepository = syncRunRepository;
        this.bootInstant = Instant.now();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOrphanedSyncRuns() {
        List<SyncRun> orphaned = syncRunRepository.findAllByCompletedAtIsNullAndStartedAtBefore(bootInstant);
        if (orphaned.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        orphaned.forEach(syncRun -> syncRun.complete(false, now));
        syncRunRepository.saveAll(orphaned);
        log.warn("Reconciled {} orphaned sync_run row(s) left running by a previous instance", orphaned.size());
    }
}
