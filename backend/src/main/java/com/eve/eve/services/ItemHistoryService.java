package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.models.dto.ItemHistoryPointDto;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Backs GET /market/items/{type_id}/history. Kept as its own small class rather than a new method
 * on ManageMarketInformationService (already ~328 lines, at this project's 300-line class
 * guideline) - this is also a wholly separate read-only concern from that class's sync/profits
 * responsibilities, so it has no reason to share its single-flight-guard state or constructor
 * dependencies.
 */
@Service
public class ItemHistoryService {

    private final ItemSnapshotRepository itemSnapshotRepository;
    private final EsiProperties esiProperties;

    public ItemHistoryService(ItemSnapshotRepository itemSnapshotRepository, EsiProperties esiProperties) {
        this.itemSnapshotRepository = itemSnapshotRepository;
        this.esiProperties = esiProperties;
    }

    /**
     * Returns the type_id's recorded snapshots from the last {@code days} days, oldest first.
     * Returns an empty list (never throws) when the type_id has no rows at all - this is a read
     * of possibly-sparse data, not a resource-existence check.
     *
     * @throws UnknownHubException if hub does not match any configured hub (eve-034)
     */
    public List<ItemHistoryPointDto> getHistory(Integer typeId, int days, String hub) {
        esiProperties.requireHub(hub);
        Date cutoff = Date.from(Instant.now().minus(days, ChronoUnit.DAYS));
        // eve-044: buy-only snapshots carry no sell price or profit - not points of this chart.
        List<ItemSnapshot> snapshots = itemSnapshotRepository.findHistorySince(typeId, hub, cutoff).stream()
                .filter(snapshot -> snapshot.getSellPrice() != null)
                .toList();
        return reduceToLatestPerUtcCalendarDay(snapshots).stream()
                .map(ItemHistoryService::toDto)
                .collect(Collectors.toList());
    }

    /**
     * Reduces snapshots (expected ascending by date) to one per UTC calendar day: the LATEST
     * snapshot of each day. The DB can legitimately hold several real snapshots per day (the sync
     * now runs 4x daily), but the history endpoint must still show roughly one point per day,
     * matching the approved design. A LinkedHashMap keyed by UTC calendar day preserves
     * first-seen day order while each later-same-day snapshot overwrites the value stored for its
     * day, so the last write per key is always the latest timestamp for that day given ascending
     * input.
     */
    private static List<ItemSnapshot> reduceToLatestPerUtcCalendarDay(List<ItemSnapshot> snapshots) {
        Map<LocalDate, ItemSnapshot> latestPerDay = new LinkedHashMap<>();
        for (ItemSnapshot snapshot : snapshots) {
            LocalDate utcDay = snapshot.getDate().toInstant().atZone(ZoneOffset.UTC).toLocalDate();
            latestPerDay.put(utcDay, snapshot);
        }
        return new ArrayList<>(latestPerDay.values());
    }

    private static ItemHistoryPointDto toDto(ItemSnapshot snapshot) {
        String date = snapshot.getDate() == null ? null : snapshot.getDate().toInstant().toString();
        return new ItemHistoryPointDto(
                snapshot.getItem().getName(),
                date,
                snapshot.getBuyPrice(),
                snapshot.getSellPrice(),
                snapshot.getPercentageProfit(),
                snapshot.getCashFlow());
    }
}
