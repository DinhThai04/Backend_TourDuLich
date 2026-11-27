package com.sgutour.catalog.tour.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.util.List;

@Entity
@BatchSize(size = 50)
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Tour {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(nullable = false)
    private String tourProgram;

    @Column(nullable = false)
    private String tourTitle;

    @Column(nullable = false)
    private String description;

    @Column(nullable = false)
    private int duration;

    @ManyToOne(fetch = FetchType.LAZY)
    @BatchSize(size = 50)
    @JoinColumn(nullable = false, name = "departure_location_id")
    private Location departureLocation;

    @ManyToOne(fetch = FetchType.LAZY)
    @BatchSize(size = 50)
    @JoinColumn(nullable = false, name = "destination_id")
    private Location destinationLocation;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal basePrice;

    @ManyToOne(fetch = FetchType.LAZY)
    @BatchSize(size = 50)
    @JoinColumn(nullable = false, name = "vehicle_id")
    private Vehicle vehicle;

    @Column(nullable = false, name = "price_id")
    private Long tourPriceId;

    @OneToMany(mappedBy = "tour", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<TourDeparture> tourDepartures;
}
