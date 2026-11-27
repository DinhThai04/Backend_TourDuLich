package com.sgutour.catalog.pricing.service;

import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;

import java.util.List;

public interface AdvicePricingLookup {
    List<TourPriceResponse> prices(List<Long> ids);
}
