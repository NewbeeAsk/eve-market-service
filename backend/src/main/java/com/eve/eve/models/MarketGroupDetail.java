package com.eve.eve.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.List;

/**
 * One market group's detail, as returned by ESI's GET /markets/groups/{market_group_id}/ (shape
 * live-verified against the real esi.evetech.net on 2026-11-23: a root group carries no
 * "parent_group_id" key at all, e.g. {"description":"...","market_group_id":2,"name":"Blueprints
 * & Reactions","types":[]}; a child group adds it, e.g. market_group_id 61 carries
 * "parent_group_id":5). Unlike ItemDetail/HistoryDetail (which keep ESI's literal snake_case
 * field names since no renaming is needed), this class's field names are the camelCase names
 * MarketGroupService/MarketGroupNodeDto are specified to use, so each ESI field needs an explicit
 * @JsonProperty to map the snake_case JSON key onto it.
 */
public class MarketGroupDetail {
    @Getter @JsonProperty("market_group_id") int marketGroupId;
    @Getter @JsonProperty("name") String name;
    @Getter @JsonProperty("description") String description;
    @Getter @JsonProperty("parent_group_id") Integer parentGroupId;
    @Getter @JsonProperty("types") List<Integer> typeIds;

    public MarketGroupDetail(int marketGroupId, String name, String description, Integer parentGroupId,
                              List<Integer> typeIds) {
        this.marketGroupId = marketGroupId;
        this.name = name;
        this.description = description;
        this.parentGroupId = parentGroupId;
        this.typeIds = typeIds;
    }

    public MarketGroupDetail() {
    }
}
