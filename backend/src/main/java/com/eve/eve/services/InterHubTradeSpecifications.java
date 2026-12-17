package com.eve.eve.services;

import com.eve.eve.models.InterHubTrade;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** eve-037: the WHERE clause of the Inter-Hub Trading list, all conditions ANDed. */
final class InterHubTradeSpecifications {

    private static final char LIKE_ESCAPE_CHAR = '\\';

    private InterHubTradeSpecifications() {
    }

    /**
     * @param sortField the entity field the page is sorted by, or null: its NULL rows are left
     *                  out, because Postgres would put them first in a descending sort and an item
     *                  without that value tells nothing in a list sorted by it
     */
    static Specification<InterHubTrade> build(String fromHub, String toHub, LocalDate tradeDate,
                                              InterHubTradeQuery query, String sortField) {
        return (root, criteriaQuery, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("fromHub"), fromHub));
            predicates.add(cb.equal(root.get("toHub"), toHub));
            predicates.add(cb.equal(root.get("tradeDate"), tradeDate));
            String q = query.q() == null ? null : query.q().strip();
            if (q != null && !q.isEmpty()) {
                predicates.add(cb.like(cb.lower(root.get("item").get("name")),
                        "%" + escapeLikeWildcards(q.toLowerCase(Locale.ROOT)) + "%", LIKE_ESCAPE_CHAR));
            }
            addRange(predicates, cb, root.get("instantProfitPct"), query.instantProfitPctMin(), query.instantProfitPctMax());
            addRange(predicates, cb, root.get("orderProfitPct"), query.orderProfitPctMin(), query.orderProfitPctMax());
            addRange(predicates, cb, root.get("fromCashFlow"), query.fromTurnoverMin(), query.fromTurnoverMax());
            addRange(predicates, cb, root.get("toCashFlow"), query.toTurnoverMin(), query.toTurnoverMax());
            if (query.hideJunk()) {
                Path<Double> fromBuy = root.get("fromBuyPrice");
                Path<Double> fromSell = root.get("fromSellPrice");
                Path<Double> toSell = root.get("toSellPrice");
                Expression<Double> buyFloor = cb.prod(fromSell, InterHubTradeService.JUNK_BUY_RATIO);
                predicates.add(cb.or(cb.isNull(fromBuy), cb.isNull(fromSell), cb.ge(fromBuy, buyFloor)));
                Expression<Double> sellCeiling = cb.prod(fromSell, InterHubTradeService.JUNK_TO_SELL_RATIO);
                predicates.add(cb.or(cb.isNull(toSell), cb.isNull(fromSell), cb.le(toSell, sellCeiling)));
            }
            if (sortField != null) {
                Path<Object> sorted = sortField.contains(".")
                        ? root.get(sortField.substring(0, sortField.indexOf('.'))).get(sortField.substring(sortField.indexOf('.') + 1))
                        : root.get(sortField);
                predicates.add(cb.isNotNull(sorted));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static void addRange(List<Predicate> predicates, CriteriaBuilder cb, Path<Double> path, Double min, Double max) {
        if (min != null) {
            predicates.add(cb.greaterThanOrEqualTo(path, min));
        }
        if (max != null) {
            predicates.add(cb.lessThanOrEqualTo(path, max));
        }
    }

    private static String escapeLikeWildcards(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
