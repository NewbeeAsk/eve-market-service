package com.eve.eve.models;

import jakarta.persistence.*;
import lombok.Getter;

// Static master data: one row per EVE type_id (name/group), never a price/history snapshot.
// type_id is the real primary key (no surrogate id, no @GeneratedValue) - ESI's own id for the
// item, seeded once and never duplicated. All price/profit/history data that used to live here
// moved to ItemSnapshot (eve-031): a type_id's price/volume/cash-flow changes every sync run, but
// its name/group do not, so collapsing both into one ever-growing table was the wrong shape.
@Entity
@Table(name = "item")
public class Item {
    @Id
    @Column(name = "type_id")
    @Getter
    Integer type_id;

    @Getter
    @Column(name = "name", nullable = false)
    String name;

    @Getter
    @Column(name = "group_id")
    Integer group_id;

    // eve-043: m3 of one unit as it sits in a hangar or cargo hold - ESI's packaged_volume, or
    // volume for types that cannot be repackaged. Null means "not fetched from ESI yet"
    // (ItemMasterSeeder backfills those), not "no volume".
    @Getter
    @Column(name = "packaged_volume")
    Double packagedVolume;

    public Item(Integer type_id, String name, Integer group_id) {
        this(type_id, name, group_id, null);
    }

    public Item(Integer type_id, String name, Integer group_id, Double packagedVolume) {
        this.type_id = type_id;
        this.name = name;
        this.group_id = group_id;
        this.packagedVolume = packagedVolume;
    }

    public Item() {}
}
