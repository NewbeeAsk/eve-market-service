package com.eve.eve.models.dto;

import lombok.Getter;

/** eve-035: one item (a leaf) of the market group tree - its type_id and English name. */
public class MarketGroupItemDto {
    @Getter Integer typeId;
    @Getter String name;

    public MarketGroupItemDto(Integer typeId, String name) {
        this.typeId = typeId;
        this.name = name;
    }

    public MarketGroupItemDto() {
    }
}
