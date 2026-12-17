package com.eve.eve.models.dto;

import lombok.Getter;

import java.util.List;

/**
 * One node of the market category/group tree, backing GET /market/groups. Nests recursively via
 * {@code children}; the root call (MarketGroupService.getGroupTree()) returns a List of only the
 * root nodes (those whose ESI market_group_id has no parent_group_id).
 */
public class MarketGroupNodeDto {
    @Getter Integer id;
    @Getter String name;
    @Getter List<MarketGroupNodeDto> children;
    @Getter List<Integer> typeIds;
    // eve-035: the group's items with their names, sorted by name, for the Market page's tree.
    // typeIds stays for existing callers; an item with no row in the item master table is left
    // out of items (and logged by MarketGroupService), never shown nameless.
    @Getter List<MarketGroupItemDto> items;

    public MarketGroupNodeDto(Integer id, String name, List<MarketGroupNodeDto> children, List<Integer> typeIds) {
        this(id, name, children, typeIds, List.of());
    }

    public MarketGroupNodeDto(Integer id, String name, List<MarketGroupNodeDto> children, List<Integer> typeIds,
                              List<MarketGroupItemDto> items) {
        this.id = id;
        this.name = name;
        this.children = children;
        this.typeIds = typeIds;
        this.items = items;
    }

    public MarketGroupNodeDto() {
    }
}
