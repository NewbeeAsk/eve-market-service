package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.models.dto.AppraisalDto;
import com.eve.eve.models.dto.AppraisalItemDto;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * eve-043: values a pasted list of items at one hub - what it fetches when sold straight into the
 * buy orders (quick sell), what it would fetch at the lowest sell order, and the split between
 * the two. Prices are the hub's latest snapshot (is_latest), so this never calls ESI: they are at
 * most one sync (6 hours) old, the same prices the rest of the site shows.
 */
@Service
public class AppraisalService {

    private static final Logger log = LoggerFactory.getLogger(AppraisalService.class);

    public static final int MAX_TEXT_LENGTH = 200_000;
    public static final int MAX_LINES = 1_000;

    private final ItemRepository itemRepository;
    private final ItemSnapshotRepository itemSnapshotRepository;
    private final EsiProperties esiProperties;

    public AppraisalService(ItemRepository itemRepository, ItemSnapshotRepository itemSnapshotRepository,
                            EsiProperties esiProperties) {
        this.itemRepository = itemRepository;
        this.itemSnapshotRepository = itemSnapshotRepository;
        this.esiProperties = esiProperties;
    }

    public AppraisalDto appraise(String hubSlug, String text) {
        String hub = esiProperties.requireHub(hubSlug).getSlug();
        if (text == null || text.isBlank()) {
            throw new InvalidAppraisalException("Paste at least one item");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new InvalidAppraisalException("The list is too long - at most " + MAX_TEXT_LENGTH + " characters");
        }
        List<AppraisalParser.Line> lines = AppraisalParser.parse(text);
        if (lines.size() > MAX_LINES) {
            throw new InvalidAppraisalException("The list is too long - at most " + MAX_LINES + " lines");
        }

        Set<String> candidateNames = lines.stream()
                .flatMap(line -> line.readings().stream())
                .map(reading -> reading.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<Item> matches = candidateNames.isEmpty() ? List.of() : itemRepository.findByLowerNameIn(candidateNames);
        Map<Integer, ItemSnapshot> latestByTypeId = matches.isEmpty() ? Map.of()
                : itemSnapshotRepository.findLatestAtHub(hub, matches.stream().map(Item::getType_id).toList()).stream()
                        .collect(Collectors.toMap(s -> s.getItem().getType_id(), Function.identity(), (a, b) -> a));
        Map<String, Item> itemByLowerName = pickOnePerName(matches, latestByTypeId);

        Map<Integer, Long> quantityByTypeId = new LinkedHashMap<>();
        Map<Integer, Item> itemByTypeId = new HashMap<>();
        List<String> unknownLines = new ArrayList<>();
        for (AppraisalParser.Line line : lines) {
            if (line.readings().isEmpty()) {
                continue; // e.g. "[Empty High slot]"
            }
            AppraisalParser.Reading match = null;
            Item item = null;
            for (AppraisalParser.Reading reading : line.readings()) {
                item = itemByLowerName.get(reading.name().toLowerCase(Locale.ROOT));
                if (item != null) {
                    match = reading;
                    break;
                }
            }
            if (match == null) {
                unknownLines.add(line.text());
                continue;
            }
            quantityByTypeId.merge(item.getType_id(), match.quantity(), Long::sum);
            itemByTypeId.put(item.getType_id(), item);
        }

        List<AppraisalItemDto> rows = new ArrayList<>();
        double buyTotal = 0;
        double sellTotal = 0;
        double volumeTotal = 0;
        Date pricesAsOf = null;
        for (Map.Entry<Integer, Long> entry : quantityByTypeId.entrySet()) {
            Item item = itemByTypeId.get(entry.getKey());
            long quantity = entry.getValue();
            ItemSnapshot snapshot = latestByTypeId.get(entry.getKey());
            Double buyPrice = snapshot == null ? null : snapshot.getBuyPrice();
            Double sellPrice = snapshot == null ? null : snapshot.getSellPrice();
            Double unitVolume = item.getPackagedVolume();
            Double rowBuy = buyPrice == null ? null : buyPrice * quantity;
            Double rowSell = sellPrice == null ? null : sellPrice * quantity;
            Double rowVolume = unitVolume == null ? null : unitVolume * quantity;
            buyTotal += rowBuy == null ? 0 : rowBuy;
            sellTotal += rowSell == null ? 0 : rowSell;
            volumeTotal += rowVolume == null ? 0 : rowVolume;
            if (snapshot != null && snapshot.getDate() != null
                    && (pricesAsOf == null || snapshot.getDate().after(pricesAsOf))) {
                pricesAsOf = snapshot.getDate();
            }
            rows.add(new AppraisalItemDto(item.getType_id(), item.getName(), quantity, unitVolume, rowVolume,
                    buyPrice, rowBuy, sellPrice, rowSell));
        }
        // Most valuable first, like the game's own appraisal; unpriced rows last.
        rows.sort(Comparator.comparing(AppraisalItemDto::buyTotal, Comparator.nullsLast(Comparator.reverseOrder())));

        log.info("Appraisal at {}: {} line(s), {} item type(s) matched ({} priced), {} line(s) not recognised",
                hub, lines.size(), rows.size(), rows.stream().filter(r -> r.buyPrice() != null).count(), unknownLines.size());
        return new AppraisalDto(hub, rows, unknownLines, buyTotal, sellTotal, (buyTotal + sellTotal) / 2,
                volumeTotal, pricesAsOf);
    }

    /**
     * Several type_ids can share a name (unpublished copies of an item). Prefer the one the hub
     * actually trades (has a snapshot), then the lowest type_id - the original.
     */
    private static Map<String, Item> pickOnePerName(List<Item> matches, Map<Integer, ItemSnapshot> latestByTypeId) {
        Comparator<Item> preference = Comparator
                .comparing((Item item) -> latestByTypeId.containsKey(item.getType_id()) ? 0 : 1)
                .thenComparing(Item::getType_id);
        Map<String, Item> byName = new HashMap<>();
        for (Item item : matches) {
            byName.merge(item.getName().toLowerCase(Locale.ROOT), item,
                    (current, candidate) -> preference.compare(candidate, current) < 0 ? candidate : current);
        }
        return byName;
    }
}
