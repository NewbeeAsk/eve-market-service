package com.eve.eve.models.dto;

import lombok.Getter;

import java.util.List;

public class SyncRunsPageDto {
    @Getter List<SyncRunDto> content;
    @Getter int page;
    @Getter int size;
    @Getter long totalElements;

    public SyncRunsPageDto(List<SyncRunDto> content, int page, int size, long totalElements) {
        this.content = content;
        this.page = page;
        this.size = size;
        this.totalElements = totalElements;
    }

    public SyncRunsPageDto() {}
}
