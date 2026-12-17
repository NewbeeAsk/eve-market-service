package com.eve.eve.models.dto;

/** eve-037: one day of an item's route history (date is yyyy-MM-dd); fields as in InterHubTradeDto. */
public record InterHubHistoryPointDto(String date,
                                      Double fromBuyPrice, Double fromSellPrice, Double toBuyPrice, Double toSellPrice,
                                      Double instantProfitPct, Double orderProfitPct,
                                      Double fromTurnover, Double toTurnover) {
}
