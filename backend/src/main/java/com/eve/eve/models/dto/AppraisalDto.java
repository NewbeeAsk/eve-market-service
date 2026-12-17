package com.eve.eve.models.dto;

import java.util.Date;
import java.util.List;

/**
 * eve-043: POST /market/appraisal's answer. buyTotal is the quick-sell value (every item sold into
 * the hub's best buy order), sellTotal the value at the lowest sell order, splitTotal halfway
 * between. Totals add up only the items that have a price. unknownLines are the pasted lines that
 * matched no item. pricesAsOf is the newest snapshot used.
 */
public record AppraisalDto(String hub,
                           List<AppraisalItemDto> items,
                           List<String> unknownLines,
                           double buyTotal,
                           double sellTotal,
                           double splitTotal,
                           double volumeTotal,
                           Date pricesAsOf) {
}
