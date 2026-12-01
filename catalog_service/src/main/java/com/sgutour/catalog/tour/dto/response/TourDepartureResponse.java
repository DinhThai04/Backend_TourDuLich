package com.sgutour.catalog.tour.dto.response;

import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class TourDepartureResponse {
    int id;
    String tourCode;
    LocalDateTime departureDate;
    OffsetDateTime bookingCloseAt;
    LocalDateTime returnDate;
    Short availableSeats;
    Integer capacity;
    String operationalStatus;
    String operatingVehicleId;
    long version;
    int tourId;
    TourPriceResponse tourPrice;
}
