package com.eve.eve.services;

import com.eve.eve.models.OrderDetail;
import com.eve.eve.models.UniverseName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * eve-035: turns the location_id of market orders into the names the in-game market window
 * shows ("Jita IV - Moon 4 - Caldari Navy Assembly Plant").
 *
 * NPC stations resolve through ESI's public POST /universe/names/. Player structures (64-bit
 * ids) do not: their names need an authenticated /universe/structures/{id} call (live-verified
 * 401 on 2026-12-16), so they are shown as "Player structure (<system name>)", the system coming
 * from the order's own system_id, which /universe/names/ does resolve.
 *
 * Station and system names never change, so every resolved name is cached for the life of the
 * process. A failed /universe/names/ call does not fail the order book (the prices are what
 * matters; names are labels): it is logged and those locations are shown as "Location <id>",
 * and they are retried on the next request since nothing is cached for them.
 */
@Service
public class LocationNameService {

    private static final Logger log = LoggerFactory.getLogger(LocationNameService.class);
    // ESI's documented maximum number of ids per POST /universe/names/ call.
    private static final int MAX_IDS_PER_CALL = 1000;

    private final EsiMarketClient esiMarketClient;
    private final Map<Long, String> nameCache = new ConcurrentHashMap<>();

    public LocationNameService(EsiMarketClient esiMarketClient) {
        this.esiMarketClient = esiMarketClient;
    }

    static boolean isPlayerStructure(long locationId) {
        return locationId > Integer.MAX_VALUE;
    }

    /** Returns a display name for every distinct location_id among the given orders. */
    public Map<String, String> resolveLocationNames(List<OrderDetail> orders) {
        Set<Long> idsToResolve = new LinkedHashSet<>();
        for (OrderDetail order : orders) {
            long locationId = Long.parseLong(order.getLocation_id());
            if (!isPlayerStructure(locationId)) {
                idsToResolve.add(locationId);
            } else if (order.getSystem_id() != null) {
                idsToResolve.add(order.getSystem_id());
            }
        }
        resolveMissing(idsToResolve);

        Map<String, String> namesByLocationId = new HashMap<>();
        for (OrderDetail order : orders) {
            long locationId = Long.parseLong(order.getLocation_id());
            namesByLocationId.computeIfAbsent(order.getLocation_id(), key -> displayName(locationId, order.getSystem_id()));
        }
        return namesByLocationId;
    }

    private String displayName(long locationId, Long systemId) {
        if (!isPlayerStructure(locationId)) {
            return nameCache.getOrDefault(locationId, "Location " + locationId);
        }
        String systemName = systemId == null ? null : nameCache.get(systemId);
        return systemName == null ? "Player structure" : "Player structure (" + systemName + ")";
    }

    private void resolveMissing(Set<Long> ids) {
        List<Long> missing = new ArrayList<>();
        for (Long id : ids) {
            if (!nameCache.containsKey(id)) {
                missing.add(id);
            }
        }
        for (int from = 0; from < missing.size(); from += MAX_IDS_PER_CALL) {
            List<Long> batch = missing.subList(from, Math.min(from + MAX_IDS_PER_CALL, missing.size()));
            try {
                for (UniverseName name : esiMarketClient.getNames(batch).body()) {
                    nameCache.put(name.getId(), name.getName());
                }
            } catch (EsiClientException e) {
                log.warn("Could not resolve {} location name(s) via /universe/names/ - showing their ids instead: {}",
                        batch.size(), e.getMessage());
            }
        }
    }
}
