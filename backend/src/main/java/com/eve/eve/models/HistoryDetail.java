package com.eve.eve.models;

import lombok.Getter;

import java.util.Date;

public class HistoryDetail {
    @Getter Double average;
    @Getter Double highest;
    @Getter Double lowest;
    @Getter Integer order_count;
    @Getter Double volume;
    @Getter Date date;

    public HistoryDetail(Double average, Double highest, Double lowest, Integer order_count, Double volume, Date date) {
        this.average = average;
        this.highest = highest;
        this.lowest = lowest;
        this.order_count = order_count;
        this.volume = volume;
        this.date = date;
    }

    public HistoryDetail() {
        this.average = Double.valueOf(0);
        this.highest = Double.valueOf(0);
        this.lowest = Double.valueOf(0);
        this.order_count = 0;
        this.volume = Double.valueOf(0);
        this.date = new Date();
    }
}
