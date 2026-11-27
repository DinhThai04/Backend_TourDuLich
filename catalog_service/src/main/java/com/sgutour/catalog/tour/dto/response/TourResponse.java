package com.sgutour.catalog.tour.dto.response;

import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;

import java.math.BigDecimal;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class TourResponse {
    int id;
    String tourProgram;
    String tourTitle;
    String description;
    int duration;
    LocationResponse departureCity;
    LocationResponse destinationCity;
    BigDecimal basePrice;
    VehicleResponse vehicle;
    TourPriceResponse tourPrice;
    List<TourDepartureResponse> departures;
    List<String> imageIds;
    String imageUploadStatus;
    String imageUploadMessage;
    boolean priceStale;
}
