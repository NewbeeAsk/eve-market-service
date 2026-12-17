package com.eve.eve.services;

import com.eve.eve.config.EsiProperties;
import com.eve.eve.models.InterHubTrade;
import com.eve.eve.models.Item;
import com.eve.eve.models.dto.InterHubItemHistoryDto;
import com.eve.eve.models.dto.InterHubHistoryPointDto;
import com.eve.eve.models.dto.InterHubTradeDto;
import com.eve.eve.models.dto.InterHubTradesPageDto;
import com.eve.eve.repositories.InterHubTradeRepository;
import com.eve.eve.repositories.ItemRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * eve-037: reads the precomputed Inter-Hub Trading rows (see InterHubTradeBuilder). The list
 * shows the route's newest day; the history shows its last N days.
 */
@Service
public class InterHubTradeService {

    /** Rows whose From buy price is below this share of the From sell price are "junk" (user decision: 50%). */
    public static final double JUNK_BUY_RATIO = 0.5;

    /**
     * Rows whose To sell price is more than this many times the From sell price are "junk" too
     * (user decision, 2026-12-17): a lone overpriced sell order left as the hub station's only
     * offer, e.g. 50MN Microwarpdrive I at Amarr for 319M while every other hub sells it for ~300K.
     */
    public static final double JUNK_TO_SELL_RATIO = 3.0;

    // API sort key -> entity field. LinkedHashMap so the error message lists them in a stable order.
    private static final Map<String, String> SORT_FIELDS = new LinkedHashMap<>();

    static {
        SORT_FIELDS.put("name", "item.name");
        SORT_FIELDS.put("fromBuyPrice", "fromBuyPrice");
        SORT_FIELDS.put("fromSellPrice", "fromSellPrice");
        SORT_FIELDS.put("toBuyPrice", "toBuyPrice");
        SORT_FIELDS.put("toSellPrice", "toSellPrice");
        SORT_FIELDS.put("instantProfitPct", "instantProfitPct");
        SORT_FIELDS.put("orderProfitPct", "orderProfitPct");
        SORT_FIELDS.put("fromTurnover", "fromCashFlow");
        SORT_FIELDS.put("toTurnover", "toCashFlow");
    }

    static final String DEFAULT_SORT = "orderProfitPct";

    private final InterHubTradeRepository repository;
    private final ItemRepository itemRepository;
    private final EsiProperties esiProperties;

    public InterHubTradeService(InterHubTradeRepository repository, ItemRepository itemRepository, EsiProperties esiProperties) {
        this.repository = repository;
        this.itemRepository = itemRepository;
        this.esiProperties = esiProperties;
    }

    /**
     * @throws UnknownHubException         if from or to is not a configured hub
     * @throws InvalidProfitQueryException if from equals to, a min exceeds its max, or sort/order is unknown
     */
    public InterHubTradesPageDto getTrades(String fromHub, String toHub, int page, int size,
                                           String sort, String order, InterHubTradeQuery query) {
        validateRoute(fromHub, toHub);
        validateRange("instantProfitPctMin", "instantProfitPctMax", query.instantProfitPctMin(), query.instantProfitPctMax());
        validateRange("orderProfitPctMin", "orderProfitPctMax", query.orderProfitPctMin(), query.orderProfitPctMax());
        validateRange("fromTurnoverMin", "fromTurnoverMax", query.fromTurnoverMin(), query.fromTurnoverMax());
        validateRange("toTurnoverMin", "toTurnoverMax", query.toTurnoverMin(), query.toTurnoverMax());
        if (order != null && !order.equalsIgnoreCase("asc") && !order.equalsIgnoreCase("desc")) {
            throw new InvalidProfitQueryException("order must be asc or desc");
        }
        String sortKey = sort == null ? DEFAULT_SORT : sort;
        String sortField = SORT_FIELDS.get(sortKey);
        if (sortField == null) {
            throw new InvalidProfitQueryException("sort must be one of " + SORT_FIELDS.keySet());
        }
        // Profit and turnover read best highest first, so that is the default; names A to Z.
        boolean descending = order == null ? !sortKey.equals("name") : order.equalsIgnoreCase("desc");

        LocalDate tradeDate = repository.findLatestTradeDate(fromHub, toHub);
        if (tradeDate == null) {
            return new InterHubTradesPageDto(List.of(), page, size, 0, null, null, null);
        }
        Sort sortSpec = (descending ? Sort.by(sortField).descending() : Sort.by(sortField).ascending())
                .and(Sort.by("id").ascending());
        Page<InterHubTrade> rows = repository.findAll(
                InterHubTradeSpecifications.build(fromHub, toHub, tradeDate, query, sortField),
                PageRequest.of(page, size, sortSpec));
        LocalDateTime[] dataAt = repository.snapshotTimes(fromHub, toHub, tradeDate);
        List<InterHubTradeDto> content = rows.getContent().stream().map(InterHubTradeService::toDto).toList();
        return new InterHubTradesPageDto(content, rows.getNumber(), rows.getSize(), rows.getTotalElements(),
                tradeDate.toString(), toUtcString(dataAt[0]), toUtcString(dataAt[1]));
    }

    /**
     * The item's name and its rows for this route over the last {@code days} days (today included), oldest first.
     */
    public InterHubItemHistoryDto getHistory(Integer typeId, String fromHub, String toHub, int days, LocalDate today) {
        validateRoute(fromHub, toHub);
        if (days < 1 || days > InterHubTradeBuilder.RETENTION_DAYS) {
            throw new InvalidProfitQueryException("days must be between 1 and " + InterHubTradeBuilder.RETENTION_DAYS);
        }
        List<InterHubHistoryPointDto> points = repository.findHistory(typeId, fromHub, toHub, today.minusDays(days - 1L)).stream()
                .map(t -> new InterHubHistoryPointDto(t.getTradeDate().toString(),
                        t.getFromBuyPrice(), t.getFromSellPrice(), t.getToBuyPrice(), t.getToSellPrice(),
                        t.getInstantProfitPct(), t.getOrderProfitPct(), t.getFromCashFlow(), t.getToCashFlow()))
                .toList();
        String name = itemRepository.findById(typeId).map(Item::getName).orElse(null);
        return new InterHubItemHistoryDto(typeId, name, points);
    }

    private void validateRoute(String fromHub, String toHub) {
        esiProperties.requireHub(fromHub);
        esiProperties.requireHub(toHub);
        if (fromHub.equals(toHub)) {
            throw new InvalidProfitQueryException("from and to must be different hubs");
        }
    }

    private static void validateRange(String minName, String maxName, Double min, Double max) {
        if (min != null && max != null && min > max) {
            throw new InvalidProfitQueryException(minName + " must not be greater than " + maxName);
        }
    }

    private static InterHubTradeDto toDto(InterHubTrade t) {
        return new InterHubTradeDto(t.getItem().getType_id(), t.getItem().getName(),
                t.getFromBuyPrice(), t.getFromSellPrice(), t.getToBuyPrice(), t.getToSellPrice(),
                t.getInstantProfitPct(), t.getOrderProfitPct(), t.getFromCashFlow(), t.getToCashFlow());
    }

    // Snapshot times are the JVM's wall-clock time (see InterHubTradeBuilder.today()).
    private static String toUtcString(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }
}
