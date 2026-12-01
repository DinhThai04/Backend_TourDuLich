package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.operations.DepartureMeetingPoint;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class CatalogDepartureEventOutbox {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public void enqueueCreated(TourDeparture departure) {
        enqueue("tour.departure.created.v1",
                "CREATED",
                departure.getId(),
                departure.getTour() != null ? departure.getTour().getId() : null,
                departure.getTourCode(),
                departure.getOperationalStatus(),
                departure.getCapacity(),
                departure.getAvailableSeats() != null ? departure.getAvailableSeats().intValue() : null,
                departure.getDepartureDate(),
                departure.getReturnDate(),
                departure.getOperatingVehicleId(),
                null,
                null);
    }

    public void enqueueUpdated(TourDeparture departure) {
        enqueueUpdated(departure, "UPDATED");
    }

    public void enqueueUpdated(TourDeparture departure, String changeType) {
        enqueue("tour.departure.updated.v1",
                changeType,
                departure.getId(),
                departure.getTour() != null ? departure.getTour().getId() : null,
                departure.getTourCode(),
                departure.getOperationalStatus(),
                departure.getCapacity(),
                departure.getAvailableSeats() != null ? departure.getAvailableSeats().intValue() : null,
                departure.getDepartureDate(),
                departure.getReturnDate(),
                departure.getOperatingVehicleId(),
                null,
                null);
    }

    public void enqueueVehicleUpdated(TourDeparture departure, String previousVehicleId) {
        enqueue("tour.departure.updated.v1",
                "VEHICLE_UPDATED",
                departure.getId(),
                departure.getTour() != null ? departure.getTour().getId() : null,
                departure.getTourCode(),
                departure.getOperationalStatus(),
                departure.getCapacity(),
                departure.getAvailableSeats() != null ? departure.getAvailableSeats().intValue() : null,
                departure.getDepartureDate(),
                departure.getReturnDate(),
                departure.getOperatingVehicleId(),
                previousVehicleId,
                null);
    }

    public void enqueueUpdated(int departureId, Integer tourId, String tourCode, String status,
                               Integer capacity, Integer availableSeats) {
        enqueue("tour.departure.updated.v1", "UPDATED", departureId, tourId, tourCode, status,
                capacity, availableSeats, null, null, null, null, null);
    }

    public void enqueueMeetingPointsUpdated(int departureId, Integer tourId, String tourCode, String status,
                                            Integer capacity, Integer availableSeats,
                                            List<DepartureMeetingPoint> meetingPoints) {
        enqueue("tour.departure.updated.v1", "MEETING_POINT_UPDATED", departureId, tourId, tourCode, status,
                capacity, availableSeats, null, null, null, null, meetingPoints);
    }

    private void enqueue(String eventType, String changeType, int departureId, Integer tourId, String tourCode,
                         String operationalStatus, Integer capacity, Integer availableSeats,
                         LocalDateTime departureDate, LocalDateTime returnDate,
                         String operatingVehicleId, String previousVehicleId,
                         List<DepartureMeetingPoint> meetingPoints) {
        String eventId = UUID.randomUUID().toString();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("eventId", eventId);
        payload.put("eventType", eventType);
        payload.put("changeType", changeType);
        payload.put("producer", "catalog-service");
        payload.put("occurredAt", Instant.now().toString());
        payload.put("correlationId", Objects.toString(MDC.get("requestId"), eventId));
        payload.put("aggregateType", "DEPARTURE");
        payload.put("aggregateId", String.valueOf(departureId));
        payload.put("departureId", departureId);
        payload.put("tourId", tourId);
        payload.put("tourCode", tourCode);
        payload.put("operationalStatus", operationalStatus);
        payload.put("capacity", capacity);
        payload.put("availableSeats", availableSeats);
        if (departureDate != null) {
            String start = departureDate.toString();
            payload.put("departureDate", start);
            payload.put("startAt", start);
        }
        if (returnDate != null) {
            String end = returnDate.toString();
            payload.put("returnDate", end);
            payload.put("endAt", end);
        }
        if (operatingVehicleId != null || "VEHICLE_UPDATED".equals(changeType)) {
            payload.put("operatingVehicleId", operatingVehicleId);
        }
        if (previousVehicleId != null || "VEHICLE_UPDATED".equals(changeType)) {
            payload.put("previousVehicleId", previousVehicleId);
        }
        if (meetingPoints != null) {
            List<Map<String, Object>> serialized = meetingPoints.stream()
                    .map(CatalogDepartureEventOutbox::meetingPointPayload)
                    .toList();
            payload.put("primaryMeetingPoint", serialized.isEmpty() ? null : serialized.getFirst());
            payload.put("meetingPoints", serialized);
        }

        jdbc.update("""
                INSERT INTO tour_outbox (
                    event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                    payload, status, attempts, available_at, created_at
                ) VALUES (?, ?, 'DEPARTURE', ?, 1, ?, 'PENDING', 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                """, eventId, eventType, String.valueOf(departureId), objectMapper.valueToTree(payload).toString());
    }

    private static Map<String, Object> meetingPointPayload(DepartureMeetingPoint point) {
        var map = new LinkedHashMap<String, Object>();
        String time = point.arrivalTime() == null ? null : point.arrivalTime().toString();
        map.put("address", point.address());
        map.put("landmark", point.landmark());
        map.put("gatherTime", time);
        map.put("arrivalTime", time);
        map.put("mapsUrl", point.directionsUrl());
        map.put("directionsUrl", point.directionsUrl());
        map.put("revisionKey", point.revisionKey());
        return map;
    }
}
