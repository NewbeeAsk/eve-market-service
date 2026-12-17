package com.eve.eve.models;

import lombok.Getter;

public class ItemDetail {
    @Getter String name;
    @Getter Integer type_id;
    @Getter Integer group_id;
    // eve-043: both optional in ESI's /universe/types/{id} response.
    @Getter Double packaged_volume;
    @Getter Double volume;

    public ItemDetail(String name, Integer type_id, Integer group_id) {
        this.type_id = type_id;
        this.group_id = group_id;
        this.name = name;
    }

    public ItemDetail(String name, Integer type_id, Integer group_id, Double packaged_volume, Double volume) {
        this(name, type_id, group_id);
        this.packaged_volume = packaged_volume;
        this.volume = volume;
    }

    /** The m3 one unit takes in a hangar: packaged if the type can be packaged, else its volume, else 0. */
    public double hangarVolume() {
        if (packaged_volume != null) {
            return packaged_volume;
        }
        return volume != null ? volume : 0.0;
    }

    public ItemDetail () {}
}
