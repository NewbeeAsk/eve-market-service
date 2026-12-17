package com.eve.eve.models.dto;

import java.util.List;

/** eve-037: an item's daily rows for one route, oldest first; name is null for an unknown type_id. */
public record InterHubItemHistoryDto(Integer typeId, String name, List<InterHubHistoryPointDto> points) {
}
