package com.eve.eve.services;

import com.eve.eve.models.ItemSnapshot;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds the single {@link Specification} used by {@link ManageMarketInformationService#GetItemProfits}
 * to combine the optional name search ({@code q}) with the optional buy/sell price, spread %, and
 * daily cash flow range filters, all under AND semantics. Each condition is added only when its
 * corresponding parameter is non-null (or non-blank for {@code q}), so omitted filters are simply
 * not part of the resulting query.
 */
final class ItemProfitSpecifications {

    private static final char LIKE_ESCAPE_CHAR = '\\';

    private ItemProfitSpecifications() {
    }

    /**
     * Escapes the JPA {@code LIKE} wildcard characters ({@code %}, {@code _}) and the escape
     * character itself ({@code \}) in {@code value}, so it is matched as a literal substring
     * rather than as a pattern. The backslash must be escaped first so the backslashes inserted
     * for {@code %} and {@code _} are not themselves re-escaped.
     */
    private static String escapeLikeWildcards(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    static Specification<ItemSnapshot> build(String hub, String trimmedQ, Double buyPriceMin, Double buyPriceMax,
                                      Double sellPriceMin, Double sellPriceMax,
                                      Double spreadPercentMin, Double spreadPercentMax,
                                      Double cashFlowMin, Double cashFlowMax) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            // eve-034: every row returned must belong to the requested hub - without this,
            // "latest snapshot per item" (below) would otherwise need to be the only thing
            // keeping cross-hub rows apart.
            predicates.add(criteriaBuilder.equal(root.get("hub"), hub));
            if (trimmedQ != null && !trimmedQ.isBlank()) {
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(root.get("item").get("name")),
                        "%" + escapeLikeWildcards(trimmedQ.toLowerCase(Locale.ROOT)) + "%",
                        LIKE_ESCAPE_CHAR));
            }
            addRangePredicates(predicates, criteriaBuilder, root.get("buyPrice"), buyPriceMin, buyPriceMax);
            addRangePredicates(predicates, criteriaBuilder, root.get("sellPrice"), sellPriceMin, sellPriceMax);
            addRangePredicates(predicates, criteriaBuilder, root.get("percentageProfit"), spreadPercentMin, spreadPercentMax);
            addRangePredicates(predicates, criteriaBuilder, root.get("cashFlow"), cashFlowMin, cashFlowMax);
            // eve-042: one row per item - its newest snapshot in this hub - via the is_latest flag
            // SnapshotLatestMarker maintains (newest = highest id, per item AND hub), read through
            // a partial index. Replaces a correlated max(id) subquery that ran once per historical
            // row, so its cost grew with every sync.
            predicates.add(criteriaBuilder.isTrue(root.get("latest")));
            // eve-044: buy-only snapshots (no sell order at the hub) have no spread to trade.
            predicates.add(criteriaBuilder.isNotNull(root.get("sellPrice")));
            return criteriaBuilder.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static void addRangePredicates(List<Predicate> predicates, CriteriaBuilder criteriaBuilder,
                                             Path<Double> path, Double min, Double max) {
        if (min != null) {
            predicates.add(criteriaBuilder.greaterThanOrEqualTo(path, min));
        }
        if (max != null) {
            predicates.add(criteriaBuilder.lessThanOrEqualTo(path, max));
        }
    }
}
