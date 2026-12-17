package com.eve.eve.models.dto;

import lombok.Getter;

/**
 * eve-035: one day of ESI's region-wide market history for an item (GET
 * /market/items/{type_id}/market-history). Unlike ItemHistoryPointDto, which is built from this
 * app's own daily sync snapshots, this comes straight from ESI and goes back about 13 months.
 * date is the UTC calendar day, "yyyy-MM-dd".
 */
public class MarketHistoryPointDto {
    @Getter String date;
    @Getter Double average;
    @Getter Double highest;
    @Getter Double lowest;
    @Getter Double volume;
    @Getter Integer orderCount;

    public MarketHistoryPointDto(String date, Double average, Double highest, Double lowest, Double volume,
                                 Integer orderCount) {
        this.date = date;
        this.average = average;
        this.highest = highest;
        this.lowest = lowest;
        this.volume = volume;
        this.orderCount = orderCount;
    }

    public MarketHistoryPointDto() {
    }
}
