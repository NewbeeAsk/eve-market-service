package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.dto.OrderBookDto;
import com.eve.eve.models.dto.OrderBookEntryDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Backs GET /market/items/{type_id}/orders. Own class, not a method on
 * ManageMarketInformationService - same reasoning already documented for ItemHistoryService
 * (eve-015) and MarketGroupService (eve-022): this is a wholly separate, read-only concern with
 * no reason to share that class's sync single-flight-guard state.
 *
 * This is a live, on-demand call per request: it calls EsiMarketClient.getBuyOrders/getSellOrders
 * directly - NOT persisted to Postgres, and deliberately NOT routed through
 * EsiRateLimiter/EsiOrderRateLimiter/EsiCallRetrier or the sync job's single-flight guard. Those
 * exist to protect the bulk sync from ESI's error-limit ban; one item's 2 calls per request is a
 * much lighter traffic shape than that bulk sync.
 *
 * eve-035: the book is for the requested hub's region (like the in-game market window, which
 * lists the whole region), and every entry carries its location's display name and whether it
 * sits at the hub's own trade station, so the Market page can default to "this station only".
 */
@Service
public class ItemOrderBookService {

    private final EsiMarketClient esiMarketClient;
    private final EsiProperties esiProperties;
    private final LocationNameService locationNameService;

    @Autowired
    public ItemOrderBookService(EsiMarketClient esiMarketClient, EsiProperties esiProperties,
                                LocationNameService locationNameService) {
        this.esiMarketClient = esiMarketClient;
        this.esiProperties = esiProperties;
        this.locationNameService = locationNameService;
    }

    ItemOrderBookService(EsiMarketClient esiMarketClient, EsiProperties esiProperties) {
        this(esiMarketClient, esiProperties, new LocationNameService(esiMarketClient));
    }

    public OrderBookDto getOrderBook(int typeId) {
        return getOrderBook(typeId, EsiProperties.DEFAULT_HUB_SLUG);
    }

    /**
     * Returns typeId's live order book in the given hub's region. An unknown/never-traded type_id
     * returns both lists empty (never throws for that reason) - this is a read of possibly-sparse
     * live data, not a resource-existence check, matching the eve-015 history endpoint's
     * precedent. An unknown hub slug throws UnknownHubException (requireHub).
     */
    public OrderBookDto getOrderBook(int typeId, String hubSlug) {
        EsiProperties.Hub hub = esiProperties.requireHub(hubSlug);
        int regionId = hub.getRegionId();
        String hubStationId = String.valueOf(hub.getStationId());
        List<OrderDetail> buyOrders = esiMarketClient.getBuyOrders(regionId, typeId).body();
        List<OrderDetail> sellOrders = esiMarketClient.getSellOrders(regionId, typeId).body();

        List<OrderDetail> allOrders = new ArrayList<>(buyOrders);
        allOrders.addAll(sellOrders);
        Map<String, String> locationNames = allOrders.isEmpty()
                ? Map.of()
                : locationNameService.resolveLocationNames(allOrders);

        List<OrderBookEntryDto> sortedBuyOrders = buyOrders.stream()
                .sorted(Comparator.comparing(OrderDetail::getPrice).reversed())
                .map(order -> toDto(order, locationNames, hubStationId))
                .collect(Collectors.toList());
        List<OrderBookEntryDto> sortedSellOrders = sellOrders.stream()
                .sorted(Comparator.comparing(OrderDetail::getPrice))
                .map(order -> toDto(order, locationNames, hubStationId))
                .collect(Collectors.toList());

        return new OrderBookDto(sortedBuyOrders, sortedSellOrders);
    }

    private static OrderBookEntryDto toDto(OrderDetail order, Map<String, String> locationNames, String hubStationId) {
        return new OrderBookEntryDto(
                order.getPrice(),
                order.getVolume_remain(),
                order.getMin_volume(),
                order.getRange(),
                order.getLocation_id(),
                order.getIssued(),
                order.getDuration(),
                locationNames.get(order.getLocation_id()),
                hubStationId.equals(order.getLocation_id()));
    }
}
