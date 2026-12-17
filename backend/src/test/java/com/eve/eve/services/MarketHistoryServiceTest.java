package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.HistoryDetail;
import com.eve.eve.models.dto.MarketHistoryPointDto;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarketHistoryServiceTest {

    private static HistoryDetail day(String isoDate, double average) {
        Date date = Date.from(LocalDate.parse(isoDate).atStartOfDay(ZoneOffset.UTC).toInstant());
        return new HistoryDetail(average, average + 1, average - 1, 100, 5000.0, date);
    }

    @Test
    void returnsTheLastNDays_oldestFirst_fromTheHubsRegion() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of())
                .withHistory(List.of(day("2026-12-15", 3.0), day("2026-12-13", 1.0), day("2026-12-14", 2.0)));
        MarketHistoryService service = new MarketHistoryService(client, new EsiProperties());

        List<MarketHistoryPointDto> result = service.getHistory(34, "amarr", 2);

        assertThat(client.regionIdSeenByGetHistory()).isEqualTo(10000043);
        assertThat(client.typeIdSeenByGetHistory()).isEqualTo(34);
        assertThat(result).extracting("date").containsExactly("2026-12-14", "2026-12-15");
        MarketHistoryPointDto last = result.get(1);
        assertThat(last.getAverage()).isEqualTo(3.0);
        assertThat(last.getHighest()).isEqualTo(4.0);
        assertThat(last.getLowest()).isEqualTo(2.0);
        assertThat(last.getVolume()).isEqualTo(5000.0);
        assertThat(last.getOrderCount()).isEqualTo(100);
    }

    @Test
    void askingForMoreDaysThanExist_returnsAllOfThem() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of())
                .withHistory(List.of(day("2026-12-15", 3.0)));
        MarketHistoryService service = new MarketHistoryService(client, new EsiProperties());

        assertThat(service.getHistory(34, "jita", 365)).hasSize(1);
    }

    @Test
    void anItemThatNeverTraded_returnsNoPoints() {
        MarketHistoryService service = new MarketHistoryService(
                new FakeOrderBookEsiMarketClient(List.of(), List.of()), new EsiProperties());

        assertThat(service.getHistory(34, "jita", 30)).isEmpty();
    }

    @Test
    void unknownHub_throwsUnknownHubException() {
        MarketHistoryService service = new MarketHistoryService(
                new FakeOrderBookEsiMarketClient(List.of(), List.of()), new EsiProperties());

        assertThatThrownBy(() -> service.getHistory(34, "nowhere", 30)).isInstanceOf(UnknownHubException.class);
    }
}
