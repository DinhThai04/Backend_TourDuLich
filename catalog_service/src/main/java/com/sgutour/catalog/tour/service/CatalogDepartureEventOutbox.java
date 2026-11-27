package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.tour.entity.TourDeparture;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class CatalogDepartureEventOutbox {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public void enqueueCreated(TourDeparture departure) {
        enqueue("tour.departure.created.v1",
                departure.getId(),
                departure.getTour() != null ? departure.getTour().getId() : null,
                departure.getTourCode(),
                departure.getOperationalStatus(),
                departure.getCapacity(),
                departure.getAvailableSeats() != null ? departure.getAvailableSeats().intValue() : null);
    }

    public void enqueueUpdated(TourDeparture departure) {
        enqueue("tour.departure.updated.v1",
                departure.getId(),
                departure.getTour() != null ? departure.getTour().getId() : null,
                departure.getTourCode(),
                departure.getOperationalStatus(),
                departure.getCapacity(),
                departure.getAvailableSeats() != null ? departure.getAvailableSeats().intValue() : null);
    }

    public void enqueueUpdated(int departureId, Integer tourId, String tourCode, String status,
                               Integer capacity, Integer availableSeats) {
        enqueue("tour.departure.updated.v1", departureId, tourId, tourCode, status, capacity, availableSeats);
    }

    private void enqueue(String eventType, int departureId, Integer tourId, String tourCode,
                         String operationalStatus, Integer capacity, Integer availableSeats) {
        String eventId = UUID.randomUUID().toString();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("eventId", eventId);
        payload.put("eventType", eventType);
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

        jdbc.update("""
                INSERT INTO tour_outbox (
                    event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                    payload, status, attempts, available_at, created_at
                ) VALUES (?, ?, 'DEPARTURE', ?, 1, ?, 'PENDING', 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                """, eventId, eventType, String.valueOf(departureId), objectMapper.valueToTree(payload).toString());
    }
}
