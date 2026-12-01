package com.sgutour.catalog.search.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
@NoArgsConstructor
public class TourDocument {
    private int id;
    private String tourProgram;
    private String tourTitle;
    private BigDecimal basePrice;
    private String departureLocation;
    private String destinationLocation;
    private String vehicle;
    private List<String> departureDates;
    private String sortKey;

    public TourDocument(int id, String tourProgram, String tourTitle, BigDecimal basePrice,
                        String departureLocation, String destinationLocation, String vehicle,
                        List<String> departureDates) {
        this.id = id;
        this.tourProgram = tourProgram;
        this.tourTitle = tourTitle;
        this.basePrice = basePrice;
        this.departureLocation = departureLocation;
        this.destinationLocation = destinationLocation;
        this.vehicle = vehicle;
        this.departureDates = departureDates;
        this.sortKey = sortKey(id);
    }

    public static String sortKey(int id) {
        return String.format("%010d", id);
    }
}
