package com.eve.eve.models.dto;

import lombok.Getter;

public class SyncTriggerResponseDto {
    @Getter String status;

    public SyncTriggerResponseDto(String status) {
        this.status = status;
    }

    public SyncTriggerResponseDto() {}
}
