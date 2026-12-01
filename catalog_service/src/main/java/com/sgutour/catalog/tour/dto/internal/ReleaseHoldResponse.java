package com.sgutour.catalog.tour.dto.internal;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReleaseHoldResponse {
    private Integer departureId;
    private Integer seatsReleased;
    private Short availableSeatsAfterRelease;
    private Integer version;
    private Boolean success;
    private String message;
}
