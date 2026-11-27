package com.sgutour.catalog.tour.dto.internal;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InternalDepartureCapacityResponse {
    private Integer departureId;
    private Integer tourId;
    private String tourCode;
    private LocalDateTime departureDate;
    private LocalDateTime returnDate;
    private Short capacity;
    private Short availableSeats;
    private Integer version;
    private Integer paidSeats;
    private Integer heldSeats;
    private Integer overdueHolds;
    private Integer historyCount;
    private Boolean hasHistory;
    private Boolean capacityMismatch;
    private List<String> issues;
    private List<String> blockingIssues;
    private List<String> warnings;
}
