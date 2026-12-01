package com.sgutour.catalog.pricing.dto.request;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class TourPriceRequest {
    BigDecimal adultPrice;
    BigDecimal childPrice;
    BigDecimal toddlerPrice;
    BigDecimal infantPrice;
    BigDecimal singleSupplementPrice;
}
