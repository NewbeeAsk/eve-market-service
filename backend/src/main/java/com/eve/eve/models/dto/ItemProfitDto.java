package com.eve.eve.models.dto;

import lombok.Getter;

public class ItemProfitDto {
    @Getter Integer typeId;
    @Getter String name;
    @Getter Double buyPrice;
    @Getter Double sellPrice;
    @Getter Double spreadPercent;
    @Getter Double dailyCashFlow;

    public ItemProfitDto(Integer typeId, String name, Double buyPrice, Double sellPrice, Double spreadPercent, Double dailyCashFlow) {
        this.typeId = typeId;
        this.name = name;
        this.buyPrice = buyPrice;
        this.sellPrice = sellPrice;
        this.spreadPercent = spreadPercent;
        this.dailyCashFlow = dailyCashFlow;
    }

    public ItemProfitDto() {}
}
