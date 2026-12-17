package com.eve.eve.models;

import lombok.Getter;

import java.util.List;

public class RegionDetail {
    @Getter List<Integer> constellations;
    @Getter String description;
    @Getter String name;
    @Getter Integer region_id;

    public RegionDetail(List<Integer> constellations, String description, String name, Integer region_id) {
        this.constellations = constellations;
        this.description = description;
        this.name = name;
        this.region_id = region_id;
    }

    public RegionDetail() {}
}
