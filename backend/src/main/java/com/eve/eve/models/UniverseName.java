package com.eve.eve.models;

import lombok.Getter;

/**
 * One entry of ESI's POST /universe/names/ response: an id resolved to its English name and
 * category ("station", "solar_system", "inventory_type", ...). Field names match ESI's JSON keys.
 */
public class UniverseName {
    @Getter Long id;
    @Getter String name;
    @Getter String category;

    public UniverseName(Long id, String name, String category) {
        this.id = id;
        this.name = name;
        this.category = category;
    }

    public UniverseName() {}
}
