package com.eve.eve.services;

/**
 * Result of {@link ItemProfitCalculator#calculate}: the resolved buy/sell prices used for the
 * spread calculation, the resulting percentage profit, and the computed daily cash flow.
 */
public record ItemProfitCalculation(double buyPrice, double sellPrice, double percentageProfit, double cashFlow) {
}
