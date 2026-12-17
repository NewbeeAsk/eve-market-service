package com.eve.eve.models.dto;

import lombok.Getter;

/**
 * One live order (a single buy OR sell side entry) in an item's order book, backing
 * GET /market/items/{type_id}/orders. Mapped 1:1 from the existing OrderDetail model (the same
 * type the sync job already uses for its buy/sell order ESI calls) - see ItemOrderBookService.
 */
public class OrderBookEntryDto {
    @Getter Double price;
    @Getter Integer volumeRemain;
    @Getter Integer minVolume;
    @Getter String range;
    @Getter String locationId;
    @Getter String issued;
    @Getter Integer duration;
    // eve-035: display name of locationId (see LocationNameService), and whether the order sits
    // at the requested hub's own trade station - the Market page filters on it by default.
    @Getter String locationName;
    @Getter boolean atHubStation;

    public OrderBookEntryDto(Double price, Integer volumeRemain, Integer minVolume, String range,
                              String locationId, String issued, Integer duration) {
        this(price, volumeRemain, minVolume, range, locationId, issued, duration, null, false);
    }

    public OrderBookEntryDto(Double price, Integer volumeRemain, Integer minVolume, String range,
                              String locationId, String issued, Integer duration,
                              String locationName, boolean atHubStation) {
        this.price = price;
        this.volumeRemain = volumeRemain;
        this.minVolume = minVolume;
        this.range = range;
        this.locationId = locationId;
        this.issued = issued;
        this.duration = duration;
        this.locationName = locationName;
        this.atHubStation = atHubStation;
    }

    public OrderBookEntryDto() {
    }
}
