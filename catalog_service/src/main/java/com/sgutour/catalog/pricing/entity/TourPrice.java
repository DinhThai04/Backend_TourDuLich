package com.sgutour.catalog.pricing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

@Entity
@Table(name = "prices")
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class TourPrice {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal adultPrice;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal childPrice;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal toddlerPrice;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal infantPrice;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal singleSupplementPrice;
}
