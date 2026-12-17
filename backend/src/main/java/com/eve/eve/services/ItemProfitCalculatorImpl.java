package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.OrderDetail;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * Faithfully replicates the buy/sell spread % and daily cash-flow math that used to live inline
 * in ManageMarketInformationService.GetItemIdList(): default price of 1.0 when a side has no
 * orders, max buy price / min sell price otherwise, percentageProfit = (sell/buy - 1) * 100, and
 * cashFlow = latest history day's average * volume (0 when no history is available).
 */
@Component
public class ItemProfitCalculatorImpl implements ItemProfitCalculator {

    private static final double DEFAULT_PRICE = 1.0;

    @Override
    public ItemProfitCalculation calculate(List<OrderDetail> buyOrders, List<OrderDetail> sellOrders, HistoryDetail latestHistory) {
        double buyPrice = resolveMaxPrice(buyOrders);
        double sellPrice = resolveMinPrice(sellOrders);
        double percentageProfit = (sellPrice / buyPrice - 1) * 100;
        double cashFlow = resolveCashFlow(latestHistory);
        return new ItemProfitCalculation(buyPrice, sellPrice, percentageProfit, cashFlow);
    }

    private double resolveMaxPrice(List<OrderDetail> orders) {
        if (orders == null || orders.isEmpty()) {
            return DEFAULT_PRICE;
        }
        return orders.stream().max(Comparator.comparing(OrderDetail::getPrice)).get().getPrice();
    }

    private double resolveMinPrice(List<OrderDetail> orders) {
        if (orders == null || orders.isEmpty()) {
            return DEFAULT_PRICE;
        }
        return orders.stream().min(Comparator.comparing(OrderDetail::getPrice)).get().getPrice();
    }

    private double resolveCashFlow(HistoryDetail latestHistory) {
        if (latestHistory == null) {
            return 0.0;
        }
        Double average = latestHistory.getAverage();
        Double volume = latestHistory.getVolume();
        return (average == null ? 0.0 : average) * (volume == null ? 0.0 : volume);
    }
}
