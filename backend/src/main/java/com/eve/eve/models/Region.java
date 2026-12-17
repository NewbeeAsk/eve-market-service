package com.eve.eve.models;

import jakarta.persistence.*;

import java.util.List;

@Entity
@Table(name = "region")
public class Region {

    @Id
    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "constellations")
    String constellations;

    @Column(name = "description")
    String description;

    @Column(name = "name")
    String name;

    @Column(name = "regionId")
    Integer regionId;

    public Region() {
    }

    public Region(List<Integer> constellations, String description, String name, Integer regionId) {
        this.constellations = constellations.toString();
        this.description = description;
        this.name = name;
        this.regionId = regionId;
    }
}
