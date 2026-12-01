package com.sgutour.catalog.tour.dto.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.sgutour.catalog.tour.config.VietnamLocalDateTimeDeserializer;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class TourDepartureRequest {
    @JsonDeserialize(using = VietnamLocalDateTimeDeserializer.class)
    LocalDateTime departureDate;
    @JsonDeserialize(using = VietnamLocalDateTimeDeserializer.class)
    LocalDateTime returnDate;
    Short availableSeats;
    Integer capacity;
    Long expectedVersion;
    boolean confirmCapacity;
    int tourId;
    String vehicleId;
}
