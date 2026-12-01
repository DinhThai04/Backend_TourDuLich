package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.tour.advice.AdviceLocations;
import com.sgutour.catalog.tour.dto.internal.HoldSeatsRequest;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.repository.TourDepartureRepository;
import com.sgutour.catalog.tour.service.DepartureCapacityReader;
import com.sgutour.catalog.tour.service.InternalDepartureService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class InternalDepartureHoldCutoffTest {
    @Test
    void refusesNewHoldWhenCutoffPassedBeforeAcquiringDepartureLock() {
        var repository = mock(TourDepartureRepository.class);
        var capacity = mock(DepartureCapacityReader.class);
        var jdbc = mock(JdbcTemplate.class);
        var departures = new InternalDepartureService(repository, capacity, jdbc, mock(AdviceLocations.class));
        var departure = new TourDeparture();
        var now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        departure.setDepartureDate(now.plusHours(2));
        when(repository.lockById(42)).thenReturn(Optional.of(departure));

        var request = HoldSeatsRequest.builder().seats(1).pickupConfirmationKey("").expiresAt(now.plusMinutes(10)).build();
        assertEquals(409, departures.holdSeats(42, request).getStatusCode().value());
        verify(repository).lockById(42);
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(capacity, jdbc);
    }

    @Test
    void internalDepartureReturnsTourAndConfiguredPriceAsSeparateIds() {
        var repository = mock(TourDepartureRepository.class);
        var departures = new InternalDepartureService(repository, mock(DepartureCapacityReader.class),
                mock(JdbcTemplate.class), mock(AdviceLocations.class));
        var tour = com.sgutour.catalog.tour.entity.Tour.builder().id(1).tourPriceId(901L).build();
        var departure = TourDeparture.builder().id(42).tour(tour).build();
        when(repository.findById(42)).thenReturn(Optional.of(departure));

        var body = departures.getDeparture(42).getBody();

        assertEquals(1, body.get("tour_id"));
        assertEquals(901L, body.get("tour_price_id"));
    }
}
