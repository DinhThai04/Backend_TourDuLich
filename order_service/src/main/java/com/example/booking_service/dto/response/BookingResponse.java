package com.example.booking_service.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@JsonInclude(JsonInclude.Include.ALWAYS)
public class BookingResponse {
    /** A saved request ended without an active hold. The client can offer a separate new request. */
    private boolean restartAllowed;
    private String id;
    private String accountId;
    private String createdAt;
    private String status;
    private boolean tripCompleted;
    private Pickup pickup;

    public record Pickup(String address, String landmark, String arrivalTime, String directionsUrl) {}
    public record GuideCard(String displayName, String avatarUrl, String publicPhone) {}
    private GuideCard guide;
    private String guideAvailableAt;
    private String tourDepartureId;
    private String message;
    private String reservationStatus;
    private String paymentDeadline;
    private boolean paymentRequiredNow;
    /** Giá đã chốt tại thời điểm đặt; null với booking cũ chưa có snapshot. */
    private String totalAmount;
    private String currency;
    private String priceSnapshotAt;
    private Map<String, String> unitPrices;
}
