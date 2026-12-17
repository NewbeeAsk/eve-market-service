package com.eve.eve.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

/**
 * One live ESI market order (field names match ESI's JSON keys so Jackson can deserialize this
 * directly - see EsiMarketClientImpl.getBuyOrders/getSellOrders). volume_remain, min_volume,
 * issued and duration were added for eve-023 (the order-book endpoint) - ESI's real order JSON
 * already carries them, this model previously just didn't capture them since nothing needed them
 * before. The original 4-arg constructor is kept (delegating, nulls for the new fields) so every
 * pre-existing call site that only cared about price/location_id/range/buyOrder (the sync
 * job's ItemProfitCalculator, which only ever reads price) keeps compiling unchanged.
 */
public class OrderDetail {
    @Getter Double price;
    @Getter String location_id;
    @Getter String range;
    // Not named is_buy_order: Lombok would generate an is_buy_order() getter, from which Jackson
    // infers the property "_buy_order", so ESI's "is_buy_order" key was silently dropped and the
    // flag was always false. The explicit @JsonProperty binds the ESI key; Lombok gives isBuyOrder().
    @Getter @JsonProperty("is_buy_order") boolean buyOrder;
    @Getter Integer volume_remain;
    @Getter Integer min_volume;
    @Getter String issued;
    @Getter Integer duration;
    // eve-034 sync speedup: the bulk region order book (EsiMarketClient.getRegionOrders) mixes
    // every type_id on one page, so each order must carry its own type_id. Null on the
    // per-type_id routes' fixtures that never needed it.
    @Getter Integer type_id;
    // eve-035: the solar system an order sits in. The Market page names a player-structure order
    // by its system, since the structure's own name needs an authenticated ESI call.
    @Getter Long system_id;

    public OrderDetail withSystemId(Long systemId) {
        this.system_id = systemId;
        return this;
    }

    public OrderDetail(Double price, String location_id, String range, boolean is_buy_order,
                        Integer volume_remain, Integer min_volume, String issued, Integer duration) {
        this.price = price;
        this.location_id = location_id;
        this.range = range;
        this.buyOrder = is_buy_order;
        this.volume_remain = volume_remain;
        this.min_volume = min_volume;
        this.issued = issued;
        this.duration = duration;
    }

    public OrderDetail(Double price, String location_id, String range, boolean is_buy_order) {
        this(price, location_id, range, is_buy_order, null, null, null, null);
    }

    /** A bulk-order-book order (eve-034 sync speedup): type_id set, eve-023 detail fields null. */
    public static OrderDetail forType(int typeId, double price, String locationId, boolean buyOrder) {
        OrderDetail order = new OrderDetail(price, locationId, "region", buyOrder);
        order.type_id = typeId;
        return order;
    }

    public OrderDetail() {}
}
