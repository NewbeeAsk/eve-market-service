package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.dto.MarketHistoryPointDto;
import org.springframework.stereotype.Service;

import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * eve-035: backs the Market page's price-history chart with ESI's own daily history for the
 * hub's region (GET /markets/{region_id}/history/). This app's sync stores only one snapshot per
 * day from the day it started running, so its own history (ItemHistoryService) is too short for a
 * chart; ESI's goes back about 13 months (live-verified 2026-12-16: 410 days for Tritanium).
 *
 * A live, on-demand single call per request, like ItemOrderBookService. getHistory already turns
 * ESI's "Type not found" 404 into an empty list (an item that has never traded), so that case
 * returns no points rather than an error.
 */
@Service
public class MarketHistoryService {

    private final EsiMarketClient esiMarketClient;
    private final EsiProperties esiProperties;

    public MarketHistoryService(EsiMarketClient esiMarketClient, EsiProperties esiProperties) {
        this.esiMarketClient = esiMarketClient;
        this.esiProperties = esiProperties;
    }

    /** The last {@code days} days of history, oldest first. */
    public List<MarketHistoryPointDto> getHistory(int typeId, String hubSlug, int days) {
        int regionId = esiProperties.requireHub(hubSlug).getRegionId();
        List<HistoryDetail> history = esiMarketClient.getHistory(regionId, typeId).body();
        List<HistoryDetail> sorted = history.stream()
                .sorted(Comparator.comparing(HistoryDetail::getDate))
                .collect(Collectors.toList());
        return sorted.subList(Math.max(0, sorted.size() - days), sorted.size()).stream()
                .map(MarketHistoryService::toDto)
                .collect(Collectors.toList());
    }

    private static MarketHistoryPointDto toDto(HistoryDetail detail) {
        String date = detail.getDate().toInstant().atZone(ZoneOffset.UTC).toLocalDate().toString();
        return new MarketHistoryPointDto(date, detail.getAverage(), detail.getHighest(), detail.getLowest(),
                detail.getVolume(), detail.getOrder_count());
    }
}
