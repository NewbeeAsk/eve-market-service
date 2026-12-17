package com.eve.eve.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.ColumnDefault;

import java.time.Instant;

@Entity
@Table(name = "sync_run")
public class SyncRun {

    @Id
    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Getter
    private Long id;

    @Column(name = "started_at", nullable = false)
    @Getter
    private Instant startedAt;

    @Column(name = "completed_at")
    @Getter
    private Instant completedAt;

    @Column(name = "succeeded")
    @Getter
    private Boolean succeeded;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false)
    @Getter
    private SyncTriggerType triggerType;

    // eve-034: which of the 5 configured trade hubs (slug, e.g. "jita") this sync run was for.
    //
    // B-1 code-review fix: @ColumnDefault is required, not cosmetic - see ItemSnapshot.hub's
    // identical comment for why (Postgres rejects a NOT NULL column add with no DEFAULT against
    // a table that already has rows, which live eve_db's sync_run table does). See
    // HubColumnDdlMigrationIntegrationTest for the regression test.
    @Getter
    @Column(name = "hub", nullable = false)
    @ColumnDefault("'jita'")
    private String hub;

    public SyncRun(Instant startedAt, SyncTriggerType triggerType, String hub) {
        this.startedAt = startedAt;
        this.triggerType = triggerType;
        this.hub = hub;
    }

    public SyncRun() {
    }

    /**
     * Records the outcome of this run once it finishes (success, failure, or rejected before it
     * could even start). Deliberately the only way to mutate completedAt/succeeded after
     * construction - keeps the entity's "still running" vs "finished" transition a single,
     * explicit step instead of two independent setters that could be called out of order.
     */
    public void complete(boolean succeeded, Instant completedAt) {
        this.succeeded = succeeded;
        this.completedAt = completedAt;
    }
}
