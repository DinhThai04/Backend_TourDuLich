package com.sgutour.catalog.tour.dto.internal;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HoldSeatsRequest {
    private Integer seats;
    private String bookingId;
    private LocalDateTime expiresAt;
    private String pickupConfirmationKey;
}
