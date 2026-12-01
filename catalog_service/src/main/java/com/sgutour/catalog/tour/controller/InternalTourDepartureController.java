package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.tour.dto.internal.HoldSeatsRequest;
import com.sgutour.catalog.tour.dto.internal.HoldSeatsResponse;
import com.sgutour.catalog.tour.dto.internal.InternalDepartureBatchRequest;
import com.sgutour.catalog.tour.dto.internal.InternalDepartureCapacityResponse;
import com.sgutour.catalog.tour.dto.internal.ReleaseHoldResponse;
import com.sgutour.catalog.tour.service.InternalDepartureService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/internal/tour/departures")
@RequiredArgsConstructor
public class InternalTourDepartureController {
    private final InternalDepartureService departures;

    @GetMapping("/operations")
    public List<Map<String, Object>> reportDepartures() {
        return departures.reportDepartures();
    }

    @GetMapping("/{id}/capacity")
    public ResponseEntity<InternalDepartureCapacityResponse> getCapacity(@PathVariable Integer id) {
        return departures.getCapacity(id);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> getDeparture(@PathVariable Integer id) {
        return departures.getDeparture(id);
    }

    @PostMapping("/batch")
    public ResponseEntity<List<Map<String, Object>>> getDeparturesBatch(
            @RequestBody(required = false) InternalDepartureBatchRequest request) {
        return departures.getDeparturesBatch(request);
    }

    @GetMapping("/{id}/itinerary")
    public List<Map<String, Object>> departureItinerary(@PathVariable int id) {
        return departures.departureItinerary(id);
    }

    @PostMapping("/{id}/hold")
    public ResponseEntity<HoldSeatsResponse> holdSeats(
            @PathVariable Integer id,
            @Valid @RequestBody HoldSeatsRequest request) {
        return departures.holdSeats(id, request);
    }

    @PutMapping("/{id}/hold/{bookingId}/confirm")
    public ResponseEntity<Void> confirmHold(@PathVariable Integer id, @PathVariable Integer bookingId) {
        return departures.confirmHold(id, bookingId);
    }

    @DeleteMapping("/{id}/hold")
    public ResponseEntity<ReleaseHoldResponse> releaseHold(
            @PathVariable Integer id,
            @RequestParam Integer seats,
            @RequestParam(required = false) Integer bookingId) {
        return departures.releaseHold(id, seats, bookingId);
    }

    @GetMapping("/users/{userId}/has-history")
    public ResponseEntity<Map<String, Object>> hasUserHistory(@PathVariable Long userId) {
        return departures.hasUserHistory(userId);
    }

    @GetMapping("/by-tour/{tourId}")
    public ResponseEntity<List<Map<String, Object>>> getDeparturesByTour(@PathVariable Integer tourId) {
        return departures.getDeparturesByTour(tourId);
    }

    @PostMapping("/{id}/operational-status")
    public ResponseEntity<Void> updateOperationalStatus(
            @PathVariable Integer id,
            @RequestParam String status) {
        return departures.updateOperationalStatus(id, status);
    }

    @PostMapping("/replacement")
    public ResponseEntity<Map<String, Object>> createReplacement(@RequestBody Map<String, Object> req) {
        return departures.createReplacement(req);
    }

    @PostMapping("/{id}/increment-version")
    public ResponseEntity<Void> incrementVersion(@PathVariable Integer id) {
        return departures.incrementVersion(id);
    }
}
