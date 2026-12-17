package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.OrderDetail;

import java.util.List;

/**
 * Computes the buy/sell spread percentage and daily cash flow for a single market type_id, kept
 * separate from HTTP (EsiMarketClient) and persistence (ItemRepository) concerns per SOLID single
 * responsibility.
 */
public interface ItemProfitCalculator {
    ItemProfitCalculation calculate(List<OrderDetail> buyOrders, List<OrderDetail> sellOrders, HistoryDetail latestHistory);
}
