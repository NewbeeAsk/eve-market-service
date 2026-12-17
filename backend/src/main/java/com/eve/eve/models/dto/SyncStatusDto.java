package com.eve.eve.models.dto;

import lombok.Getter;

public class SyncStatusDto {
    @Getter boolean running;
    @Getter String lastCompletedAt;
    @Getter Boolean lastSyncSucceeded;

    public SyncStatusDto(boolean running, String lastCompletedAt, Boolean lastSyncSucceeded) {
        this.running = running;
        this.lastCompletedAt = lastCompletedAt;
        this.lastSyncSucceeded = lastSyncSucceeded;
    }

    public SyncStatusDto(boolean running, String lastCompletedAt) {
        this(running, lastCompletedAt, null);
    }

    public SyncStatusDto() {}
}
