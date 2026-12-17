package com.eve.eve.models.dto;

import lombok.Getter;

/**
 * One configured trade hub, backing GET /market/hubs (eve-034 increment 2). Deliberately exposes
 * only slug/displayName - stationId/regionId are internal sync configuration, not needed by the
 * frontend hub selector and no reason to leak them over the wire.
 */
public class HubDto {
    @Getter String slug;
    @Getter String displayName;

    public HubDto(String slug, String displayName) {
        this.slug = slug;
        this.displayName = displayName;
    }

    public HubDto() {
    }
}
