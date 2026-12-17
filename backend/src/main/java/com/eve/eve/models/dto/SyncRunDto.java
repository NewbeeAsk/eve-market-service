package com.eve.eve.models.dto;

import lombok.Getter;

public class SyncRunDto {
    @Getter Long id;
    @Getter String startedAt;
    @Getter String completedAt;
    @Getter Long durationMillis;
    @Getter Boolean succeeded;
    @Getter String triggerType;
    @Getter String hub;

    public SyncRunDto(Long id, String startedAt, String completedAt, Long durationMillis,
                       Boolean succeeded, String triggerType, String hub) {
        this.id = id;
        this.startedAt = startedAt;
        this.completedAt = completedAt;
        this.durationMillis = durationMillis;
        this.succeeded = succeeded;
        this.triggerType = triggerType;
        this.hub = hub;
    }

    public SyncRunDto() {}
}
