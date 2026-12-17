package com.eve.eve.models.dto;

import lombok.Getter;

/**
 * One day's recorded snapshot for a single type_id, backing GET /market/items/{type_id}/history.
 * {@code name} is carried on every point (rather than once in a wrapper) because the frontend's
 * item detail page needs the item's name for its header and this endpoint is the only fetch it
 * makes - adding it here avoids a second round trip for a single string field, a trivial
 * duplication across at most a handful of points (days is small; no pagination).
 */
public class ItemHistoryPointDto {
    @Getter String name;
    @Getter String date;
    @Getter Double buyPrice;
    @Getter Double sellPrice;
    @Getter Double percentageProfit;
    @Getter Double cashFlow;

    public ItemHistoryPointDto(String name, String date, Double buyPrice, Double sellPrice,
                                Double percentageProfit, Double cashFlow) {
        this.name = name;
        this.date = date;
        this.buyPrice = buyPrice;
        this.sellPrice = sellPrice;
        this.percentageProfit = percentageProfit;
        this.cashFlow = cashFlow;
    }

    public ItemHistoryPointDto() {
    }
}
