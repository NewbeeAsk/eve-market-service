package com.eve.eve.repositories;

import com.eve.eve.models.SyncRun;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface SyncRunRepository extends JpaRepository<SyncRun, Long> {
    Page<SyncRun> findAllByOrderByStartedAtDesc(Pageable pageable);

    /**
     * Rows still "running" (completedAt IS NULL) that started before the given instant - used by
     * SyncRunReconciler at application startup, passing its own captured boot instant, to find
     * rows orphaned by a previous JVM instance that died mid-sync without ever touching a row
     * that this instance itself started (see SyncRunReconciler's Javadoc for why the
     * startedAt-before-boot-instant filter is required for that guarantee).
     */
    List<SyncRun> findAllByCompletedAtIsNullAndStartedAtBefore(Instant startedAt);
}
