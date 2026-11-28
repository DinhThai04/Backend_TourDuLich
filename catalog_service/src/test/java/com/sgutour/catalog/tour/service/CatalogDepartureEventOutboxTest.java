package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.tour.entity.Tour;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.operations.DepartureMeetingPoint;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class CatalogDepartureEventOutboxTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void vehicleUpdatedEventCarriesChangeTypeVehicleAndScheduleDetails() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var outbox = new CatalogDepartureEventOutbox(jdbc, mapper);

        var departure = TourDeparture.builder()
                .id(55)
                .tour(Tour.builder().id(7).build())
                .tourCode("SGU-055")
                .operationalStatus("OPEN")
                .capacity(45)
                .availableSeats((short) 20)
                .departureDate(LocalDateTime.of(2026, 12, 20, 6, 0))
                .returnDate(LocalDateTime.of(2026, 12, 22, 18, 0))
                .operatingVehicleId("VH-OTO-45")
                .build();

        outbox.enqueueVehicleUpdated(departure, "VH-OTO-29");

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(anyString(), anyString(), eq("tour.departure.updated.v1"), eq("55"), payloadCaptor.capture());

        JsonNode json = mapper.readTree(payloadCaptor.getValue());
        assertEquals("tour.departure.updated.v1", json.path("eventType").asText());
        assertEquals("VEHICLE_UPDATED", json.path("changeType").asText());
        assertEquals(55, json.path("departureId").asInt());
        assertEquals("VH-OTO-45", json.path("operatingVehicleId").asText());
        assertEquals("VH-OTO-29", json.path("previousVehicleId").asText());
        assertEquals("2026-12-20T06:00", json.path("startAt").asText());
        assertEquals("2026-12-22T18:00", json.path("endAt").asText());
    }

    @Test
    void meetingPointUpdatedEventCarriesPrimaryMeetingPointAndStops() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var outbox = new CatalogDepartureEventOutbox(jdbc, mapper);

        var stop1 = new DepartureMeetingPoint("273 An Dương Vương", "Cổng SGU",
                LocalTime.of(5, 45), "https://maps.google.com/?q=sgu", "rev-1");
        var stop2 = new DepartureMeetingPoint("Hàng Xanh", "Comeco",
                LocalTime.of(6, 15), "https://maps.google.com/?q=hx", "rev-2");

        outbox.enqueueMeetingPointsUpdated(55, 7, "SGU-055", "OPEN", 45, 20, List.of(stop1, stop2));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(anyString(), anyString(), eq("tour.departure.updated.v1"), eq("55"), payloadCaptor.capture());

        JsonNode json = mapper.readTree(payloadCaptor.getValue());
        assertEquals("MEETING_POINT_UPDATED", json.path("changeType").asText());
        assertEquals("273 An Dương Vương", json.path("primaryMeetingPoint").path("address").asText());
        assertEquals("05:45", json.path("primaryMeetingPoint").path("gatherTime").asText());
        assertEquals("https://maps.google.com/?q=sgu", json.path("primaryMeetingPoint").path("mapsUrl").asText());
        assertEquals("rev-1", json.path("primaryMeetingPoint").path("revisionKey").asText());
        assertEquals(2, json.path("meetingPoints").size());
    }
}
