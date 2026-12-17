package com.eve.eve.models.dto;

import lombok.Getter;

import java.util.List;

/**
 * Response body for GET /market/items/{type_id}/orders: one item's live buy/sell order book.
 * buyOrders is sorted price descending (best buy price first), sellOrders price ascending
 * (cheapest sell price first) - see ItemOrderBookService. An unknown/never-traded type_id
 * returns both lists empty rather than a 404, matching the eve-015 history endpoint's precedent
 * that this is a read of possibly-sparse live data, not a resource-existence check.
 */
public class OrderBookDto {
    @Getter List<OrderBookEntryDto> buyOrders;
    @Getter List<OrderBookEntryDto> sellOrders;

    public OrderBookDto(List<OrderBookEntryDto> buyOrders, List<OrderBookEntryDto> sellOrders) {
        this.buyOrders = buyOrders;
        this.sellOrders = sellOrders;
    }

    public OrderBookDto() {
    }
}
