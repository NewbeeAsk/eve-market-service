package com.eve.eve.services;

import com.eve.eve.models.OrderDetail;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LocationNameServiceTest {

    private static OrderDetail orderAt(String locationId, Long systemId) {
        return new OrderDetail(10.0, locationId, "region", false, 5, 1, "2026-12-16T10:00:00Z", 90)
                .withSystemId(systemId);
    }

    @Test
    void resolvesStationNames_viaUniverseNames() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of())
                .withName(60003760L, "Jita IV - Moon 4 - Caldari Navy Assembly Plant", "station");
        LocationNameService service = new LocationNameService(client);

        Map<String, String> names = service.resolveLocationNames(List.of(orderAt("60003760", 30000142L)));

        assertThat(names).containsEntry("60003760", "Jita IV - Moon 4 - Caldari Navy Assembly Plant");
        assertThat(client.namesCalls()).containsExactly(List.of(60003760L));
    }

    @Test
    void playerStructure_isNamedByItsSystem_andItsOwn64BitIdIsNeverSentToUniverseNames() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of())
                .withName(30000144L, "Perimeter", "solar_system");
        LocationNameService service = new LocationNameService(client);

        Map<String, String> names = service.resolveLocationNames(List.of(orderAt("1044752365771", 30000144L)));

        assertThat(names).containsEntry("1044752365771", "Player structure (Perimeter)");
        assertThat(client.namesCalls()).containsExactly(List.of(30000144L));
    }

    @Test
    void namesAreCached_soARepeatLookupMakesNoEsiCall() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of());
        LocationNameService service = new LocationNameService(client);

        service.resolveLocationNames(List.of(orderAt("60003760", null)));
        service.resolveLocationNames(List.of(orderAt("60003760", null)));

        assertThat(client.namesCalls()).hasSize(1);
    }

    @Test
    void anEsiFailure_fallsBackToTheIdForThatLocation_andIsRetriedNextTime() {
        FakeOrderBookEsiMarketClient client = new FakeOrderBookEsiMarketClient(List.of(), List.of()).failNames();
        LocationNameService service = new LocationNameService(client);

        Map<String, String> names = service.resolveLocationNames(List.of(orderAt("60003760", null)));
        service.resolveLocationNames(List.of(orderAt("60003760", null)));

        assertThat(names).containsEntry("60003760", "Location 60003760");
        assertThat(client.namesCalls()).hasSize(2);
    }
}
