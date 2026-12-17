package com.eve.eve.services;

import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.OrderDetail;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Pure unit tests for ItemProfitCalculatorImpl - no Spring context, no mocking (Anti-Mock rule):
 * the calculator has no collaborators to fake, only arithmetic to verify. Faithfully replicates
 * the buy/sell spread % and daily cash-flow math that used to live inline in
 * ManageMarketInformationService.GetItemIdList().
 */
class ItemProfitCalculatorImplTest {

    private final ItemProfitCalculatorImpl calculator = new ItemProfitCalculatorImpl();

    @Test
    void calculate_returnsDefaultPricesAndZeroProfit_whenBothOrderListsEmpty() {
        ItemProfitCalculation result = calculator.calculate(List.of(), List.of(), null);

        assertThat(result.buyPrice()).isEqualTo(1.0);
        assertThat(result.sellPrice()).isEqualTo(1.0);
        assertThat(result.percentageProfit()).isEqualTo(0.0, within(0.0001));
        assertThat(result.cashFlow()).isEqualTo(0.0);
    }

    /**
     * Documents inherited behavior, not a new requirement: a real ESI buy order can only ever
     * have a positive price, but the original inline code never defended against a zero buy
     * price either, so division by it was always possible in principle. percentageProfit
     * legitimately becomes +Infinity here; this test exists so a future change to that behavior
     * is a deliberate decision, not an accidental regression.
     */
    @Test
    void calculate_returnsInfinitePercentageProfit_whenBuyPriceIsZero() {
        List<OrderDetail> buyOrders = List.of(new OrderDetail(0.0, "loc", "region", true));
        List<OrderDetail> sellOrders = List.of(new OrderDetail(50.0, "loc", "region", false));

        ItemProfitCalculation result = calculator.calculate(buyOrders, sellOrders, null);

        assertThat(result.percentageProfit()).isInfinite();
    }

    /**
     * Documents inherited behavior: both sides at 0.0 makes percentageProfit 0.0/0.0, which is
     * NaN under IEEE 754 double arithmetic (unchanged from the original inline formula).
     */
    @Test
    void calculate_returnsNaNPercentageProfit_whenBothBuyAndSellPricesAreZero() {
        List<OrderDetail> buyOrders = List.of(new OrderDetail(0.0, "loc", "region", true));
        List<OrderDetail> sellOrders = List.of(new OrderDetail(0.0, "loc", "region", false));

        ItemProfitCalculation result = calculator.calculate(buyOrders, sellOrders, null);

        assertThat(result.percentageProfit()).isNaN();
    }

    /**
     * Documents inherited behavior: the 1.0 default price for a side with no orders is a
     * simplification from the original inline code, not something this extraction changed. With
     * only a sell order present, buyPrice defaults to 1.0, producing a percentageProfit far
     * larger than a real spread - preserved exactly as-is, since changing it is out of scope for
     * this extraction.
     */
    @Test
    void calculate_usesDefaultBuyPriceOfOne_whenOnlySellOrdersPresent() {
        List<OrderDetail> sellOrders = List.of(new OrderDetail(150.0, "loc", "region", false));

        ItemProfitCalculation result = calculator.calculate(List.of(), sellOrders, null);

        assertThat(result.buyPrice()).isEqualTo(1.0);
        assertThat(result.sellPrice()).isEqualTo(150.0);
        assertThat(result.percentageProfit()).isEqualTo(14900.0, within(0.0001));
    }

    @Test
    void calculate_treatsNullOrderLists_sameAsEmptyLists() {
        ItemProfitCalculation result = calculator.calculate(null, null, null);

        assertThat(result.buyPrice()).isEqualTo(1.0);
        assertThat(result.sellPrice()).isEqualTo(1.0);
    }

    @Test
    void calculate_usesMaxBuyPrice_whenMultipleBuyOrders() {
        List<OrderDetail> buyOrders = List.of(
                new OrderDetail(10.0, "loc", "region", true),
                new OrderDetail(25.0, "loc", "region", true),
                new OrderDetail(15.0, "loc", "region", true));

        ItemProfitCalculation result = calculator.calculate(buyOrders, List.of(), null);

        assertThat(result.buyPrice()).isEqualTo(25.0);
    }

    @Test
    void calculate_usesMinSellPrice_whenMultipleSellOrders() {
        List<OrderDetail> sellOrders = List.of(
                new OrderDetail(30.0, "loc", "region", false),
                new OrderDetail(12.0, "loc", "region", false),
                new OrderDetail(20.0, "loc", "region", false));

        ItemProfitCalculation result = calculator.calculate(List.of(), sellOrders, null);

        assertThat(result.sellPrice()).isEqualTo(12.0);
    }

    @Test
    void calculate_computesPercentageProfitFromBuyAndSellPrice() {
        List<OrderDetail> buyOrders = List.of(new OrderDetail(100.0, "loc", "region", true));
        List<OrderDetail> sellOrders = List.of(new OrderDetail(150.0, "loc", "region", false));

        ItemProfitCalculation result = calculator.calculate(buyOrders, sellOrders, null);

        assertThat(result.percentageProfit()).isEqualTo(50.0, within(0.0001));
    }

    @Test
    void calculate_computesCashFlowFromHistoryAverageAndVolume() {
        HistoryDetail history = new HistoryDetail(5.0, 6.0, 4.0, 3, 10.0, new java.util.Date());

        ItemProfitCalculation result = calculator.calculate(List.of(), List.of(), history);

        assertThat(result.cashFlow()).isEqualTo(50.0, within(0.0001));
    }

    @Test
    void calculate_returnsZeroCashFlow_whenHistoryIsNull() {
        ItemProfitCalculation result = calculator.calculate(List.of(), List.of(), null);

        assertThat(result.cashFlow()).isEqualTo(0.0);
    }

    @Test
    void calculate_treatsNullAverageOrVolumeAsZero_whenHistoryProvided() {
        HistoryDetail history = new HistoryDetail(null, 6.0, 4.0, 3, null, new java.util.Date());

        ItemProfitCalculation result = calculator.calculate(List.of(), List.of(), history);

        assertThat(result.cashFlow()).isEqualTo(0.0);
    }
}
