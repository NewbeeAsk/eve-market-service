package com.eve.eve.models.dto;

/**
 * eve-037: one row of the Inter-Hub Trading list. Prices are ISK, null where the hub had no
 * order on that side; profits are percentages of the buying price; turnovers are ISK per day.
 */
public record InterHubTradeDto(Integer typeId, String name,
                               Double fromBuyPrice, Double fromSellPrice, Double toBuyPrice, Double toSellPrice,
                               Double instantProfitPct, Double orderProfitPct,
                               Double fromTurnover, Double toTurnover) {
}
