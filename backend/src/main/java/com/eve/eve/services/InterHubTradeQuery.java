package com.eve.eve.services;

/**
 * eve-037: the filters of GET /market/inter-hub. Every bound is optional (null = no bound);
 * hideJunk hides rows whose From buy price is below {@link InterHubTradeService#JUNK_BUY_RATIO}
 * of the From sell price (0.01 ISK buy orders that make the order profit look huge), and rows
 * whose To sell price is above {@link InterHubTradeService#JUNK_TO_SELL_RATIO} times the From sell
 * price (a lone overpriced sell order at the To station).
 */
public record InterHubTradeQuery(String q,
                                 Double instantProfitPctMin, Double instantProfitPctMax,
                                 Double orderProfitPctMin, Double orderProfitPctMax,
                                 Double fromTurnoverMin, Double fromTurnoverMax,
                                 Double toTurnoverMin, Double toTurnoverMax,
                                 boolean hideJunk) {
}
