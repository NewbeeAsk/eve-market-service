package com.eve.eve.models.dto;

import java.util.List;

/**
 * eve-037: a page of the Inter-Hub Trading list for one route. tradeDate is the day the rows
 * were built for (yyyy-MM-dd), fromDataAt/toDataAt when each hub's data was collected (ISO-8601
 * UTC); all three are null when the route has no rows yet.
 */
public record InterHubTradesPageDto(List<InterHubTradeDto> content, int page, int size, long totalElements,
                                    String tradeDate, String fromDataAt, String toDataAt) {
}
