package com.eve.eve.models.dto;

/**
 * eve-043: one item of an appraisal. Prices come from the hub's latest snapshot; a price or volume
 * the service does not know is null (the item has no snapshot at that hub, or its volume has not
 * been fetched from ESI yet), and so are the totals that depend on it.
 */
public record AppraisalItemDto(int typeId,
                               String name,
                               long quantity,
                               Double unitVolume,
                               Double totalVolume,
                               Double buyPrice,
                               Double buyTotal,
                               Double sellPrice,
                               Double sellTotal) {
}
