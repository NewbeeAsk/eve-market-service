package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.dto.OrderBookDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ItemOrderBookServiceTest {

    @Test
    void getOrderBook_sortsBuyOrdersDescendingByPrice() {
        List<OrderDetail> buyOrders = List.of(
                new OrderDetail(10.0, "60003760", "region", true, 5, 1, "2026-11-20T10:00:00Z", 90),
                new OrderDetail(30.0, "60003760", "region", true, 5, 1, "2026-11-20T10:00:00Z", 90),
                new OrderDetail(20.0, "60003760", "region", true, 5, 1, "2026-11-20T10:00:00Z", 90));
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(buyOrders, List.of());
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        OrderBookDto result = service.getOrderBook(42);

        assertThat(result.getBuyOrders()).extracting("price")
                .containsExactly(30.0, 20.0, 10.0);
    }

    @Test
    void getOrderBook_sortsSellOrdersAscendingByPrice() {
        List<OrderDetail> sellOrders = List.of(
                new OrderDetail(50.0, "60003760", "region", false, 5, 1, "2026-11-20T10:00:00Z", 90),
                new OrderDetail(15.0, "60003760", "region", false, 5, 1, "2026-11-20T10:00:00Z", 90),
                new OrderDetail(25.0, "60003760", "region", false, 5, 1, "2026-11-20T10:00:00Z", 90));
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(), sellOrders);
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        OrderBookDto result = service.getOrderBook(42);

        assertThat(result.getSellOrders()).extracting("price")
                .containsExactly(15.0, 25.0, 50.0);
    }

    @Test
    void getOrderBook_returnsEmptyLists_whenNoOrdersExistForTypeId() {
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(), List.of());
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        OrderBookDto result = service.getOrderBook(999999);

        assertThat(result.getBuyOrders()).isEmpty();
        assertThat(result.getSellOrders()).isEmpty();
    }

    @Test
    void getOrderBook_mapsAllFields_fromOrderDetailToOrderBookEntryDto() {
        OrderDetail detail = new OrderDetail(12.5, "60003760", "region", true, 7, 2, "2026-11-20T08:30:00Z", 90);
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(detail), List.of());
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        OrderBookDto result = service.getOrderBook(42);

        assertThat(result.getBuyOrders()).hasSize(1);
        var entry = result.getBuyOrders().get(0);
        assertThat(entry.getPrice()).isEqualTo(12.5);
        assertThat(entry.getVolumeRemain()).isEqualTo(7);
        assertThat(entry.getMinVolume()).isEqualTo(2);
        assertThat(entry.getRange()).isEqualTo("region");
        assertThat(entry.getLocationId()).isEqualTo("60003760");
        assertThat(entry.getIssued()).isEqualTo("2026-11-20T08:30:00Z");
        assertThat(entry.getDuration()).isEqualTo(90);
    }

    @Test
    void getOrderBook_passesConfiguredRegionIdAndTypeId_toBothOrderCalls() {
        // eve-034: EsiProperties() already defaults to the real 5 hubs (jita's regionId=10000002
        // among them) - no explicit setter call needed any more.
        EsiProperties properties = new EsiProperties();
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(), List.of());
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, properties);

        service.getOrderBook(777);

        assertThat(fakeClient.regionIdSeenByGetBuyOrders()).isEqualTo(10000002);
        assertThat(fakeClient.typeIdSeenByGetBuyOrders()).isEqualTo(777);
        assertThat(fakeClient.regionIdSeenByGetSellOrders()).isEqualTo(10000002);
        assertThat(fakeClient.typeIdSeenByGetSellOrders()).isEqualTo(777);
    }

    @Test
    void getOrderBook_usesTheRequestedHubsRegion() {
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(), List.of());
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        service.getOrderBook(34, "amarr");

        assertThat(fakeClient.regionIdSeenByGetBuyOrders()).isEqualTo(10000043);
        assertThat(fakeClient.regionIdSeenByGetSellOrders()).isEqualTo(10000043);
    }

    @Test
    void getOrderBook_unknownHub_throwsUnknownHubException() {
        ItemOrderBookService service = new ItemOrderBookService(
                new FakeOrderBookEsiMarketClient(List.of(), List.of()), new EsiProperties());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getOrderBook(34, "nowhere"))
                .isInstanceOf(UnknownHubException.class);
    }

    @Test
    void getOrderBook_namesEachLocation_andFlagsOrdersAtTheHubStation() {
        List<OrderDetail> sellOrders = List.of(
                new OrderDetail(5.0, "60008494", "region", false, 5, 1, "2026-12-16T10:00:00Z", 90),
                new OrderDetail(6.0, "60002569", "region", false, 5, 1, "2026-12-16T10:00:00Z", 90));
        FakeOrderBookEsiMarketClient fakeClient = new FakeOrderBookEsiMarketClient(List.of(), sellOrders)
                .withName(60008494L, "Amarr VIII (Oris) - Emperor Family Academy", "station")
                .withName(60002569L, "Sarum Prime III - Moon 1 - Ministry of War", "station");
        ItemOrderBookService service = new ItemOrderBookService(fakeClient, new EsiProperties());

        OrderBookDto result = service.getOrderBook(34, "amarr");

        assertThat(result.getSellOrders()).extracting("locationName")
                .containsExactly("Amarr VIII (Oris) - Emperor Family Academy", "Sarum Prime III - Moon 1 - Ministry of War");
        assertThat(result.getSellOrders()).extracting("atHubStation").containsExactly(true, false);
    }
}
