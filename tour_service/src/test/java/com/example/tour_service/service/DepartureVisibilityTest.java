package com.example.tour_service.service;

import com.example.tour_service.dto.request.TourDepartureRequest;
import com.example.tour_service.entity.Tour;
import com.example.tour_service.entity.TourDeparture;
import com.example.tour_service.entity.Vehicle;
import com.example.tour_service.exception.AppException;
import com.example.tour_service.exception.ErrorCode;
import com.example.tour_service.operations.AdminAuditEvents;
import com.example.tour_service.repository.TourDepartureRepository;
import com.example.tour_service.repository.TourRepository;
import com.example.tour_service.repository.httpclient.PricingClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Departure ids are sequential, so an anonymous caller must not be able to enumerate closed slots. */
class DepartureVisibilityTest {
    private final TourDepartureRepository departures = mock(TourDepartureRepository.class);
    private final TourRepository tours = mock(TourRepository.class);
    private final com.example.tour_service.operations.MeetingPointService meetingPoints =
            mock(com.example.tour_service.operations.MeetingPointService.class);
    private final com.example.tour_service.repository.VehicleRepository vehicles =
            mock(com.example.tour_service.repository.VehicleRepository.class);
    private final AdminAuditEvents adminAudit = mock(AdminAuditEvents.class);
    private final PlatformTransactionManager txManager = spy(new AbstractPlatformTransactionManager() {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    });
    private final TourDepartureService service = new TourDepartureService(departures,
            tours, mock(PricingClient.class),
            mock(DepartureCapacityReader.class), mock(org.springframework.context.ApplicationEventPublisher.class),
            mock(com.example.tour_service.operations.OperationAudit.class), meetingPoints, vehicles,
            adminAudit, txManager);

    @AfterEach void clearCaller() { SecurityContextHolder.clearContext(); }

    private static TourDeparture departure(String status, LocalDateTime start) {
        return TourDeparture.builder().id(1).tourCode("SGU-TEST")
                .departureDate(start).returnDate(start.plusDays(3))
                .availableSeats((short) 10).capacity(10)
                .operationalStatus(status).version(0L)
                .tour(Tour.builder().id(7).build()).build();
    }

    private void catalogue(TourDeparture departure) {
        when(departures.findById(1)).thenReturn(Optional.of(departure));
    }

    private static AnonymousAuthenticationToken anonymous() {
        return new AnonymousAuthenticationToken("key", "guest",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS")));
    }

    @Test void anonymousCallerReadsAnOpenFutureDeparture() {
        SecurityContextHolder.getContext().setAuthentication(anonymous());
        catalogue(departure("OPEN", LocalDateTime.now().plusDays(1)));
        assertDoesNotThrow(() -> service.getTourDepartureById(1));
    }

    @Test void anonymousCallerCannotReadSuspendedOrEndedDepartures() {
        SecurityContextHolder.getContext().setAuthentication(anonymous());
        for (TourDeparture hidden : List.of(
                departure("SUSPENDED", LocalDateTime.now().plusDays(1)),
                departure("OPEN", LocalDateTime.now().minusDays(1)))) {
            catalogue(hidden);
            assertEquals(ErrorCode.TOUR_DEPARTURE_NOT_FOUND,
                    assertThrows(AppException.class, () -> service.getTourDepartureById(1)).getErrorCode());
        }
    }

    @Test void draftIsHiddenAndRequiresAValidPickupBeforeOpening() {
        var draft = departure("DRAFT", LocalDateTime.now().plusDays(2));
        catalogue(draft);
        SecurityContextHolder.getContext().setAuthentication(anonymous());
        assertThrows(AppException.class, () -> service.getTourDepartureById(1));
        when(departures.lockById(1)).thenReturn(Optional.of(draft));
        when(departures.saveAndFlush(draft)).thenReturn(draft);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT, "Thiếu điểm tập trung"))
                .doNothing().when(meetingPoints).requireValidPickup(1);
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.open(1));
        assertEquals("DRAFT", draft.getOperationalStatus());
        assertEquals("OPEN", service.open(1).getOperationalStatus());
        assertEquals("OPEN", draft.getOperationalStatus());
    }

    @Test void assignsExactlyOneConfiguredVehicleAndCanRemoveIt() {
        var draft = departure("DRAFT", LocalDateTime.now().plusDays(2));
        when(departures.lockById(1)).thenReturn(Optional.of(draft));
        when(departures.saveAndFlush(draft)).thenReturn(draft);
        var van = com.example.tour_service.entity.Vehicle.builder().id("VAN").capacity(16).build();
        var bus = com.example.tour_service.entity.Vehicle.builder().id("BUS").capacity(45).build();
        when(vehicles.findById("VAN")).thenReturn(Optional.of(van));
        when(vehicles.findById("BUS")).thenReturn(Optional.of(bus));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.assignVehicle(1, "MISSING"));
        assertEquals("VAN", service.assignVehicle(1, "VAN").getOperatingVehicleId());
        assertEquals("BUS", service.assignVehicle(1, "BUS").getOperatingVehicleId());
        org.junit.jupiter.api.Assertions.assertNull(service.assignVehicle(1, null).getOperatingVehicleId());
    }

    @Test void assignVehicleStripsWhitespaceAndTreatsBlankAsRemoval() {
        var draft = departure("DRAFT", LocalDateTime.now().plusDays(2));
        when(departures.lockById(1)).thenReturn(Optional.of(draft));
        when(departures.saveAndFlush(draft)).thenReturn(draft);
        var van16 = Vehicle.builder().id("VAN16").capacity(16).build();
        when(vehicles.findById("VAN16")).thenReturn(Optional.of(van16));

        var assigned = service.assignVehicle(1, "  VAN16  ");
        assertEquals("VAN16", assigned.getOperatingVehicleId());
        assertEquals("VAN16", draft.getOperatingVehicleId());

        var cleared = service.assignVehicle(1, "   ");
        org.junit.jupiter.api.Assertions.assertNull(cleared.getOperatingVehicleId());
        org.junit.jupiter.api.Assertions.assertNull(draft.getOperatingVehicleId());
    }

    @Test void createSetsDraftDefaultsOperatingVehicleFromTourAndEmitsAuditBeforeTx() {
        var actor = new AdminAuditEvents.Actor(7L, "admin", "SUPER_ADMIN", true);
        when(adminAudit.currentActor()).thenReturn(actor);
        var tour = Tour.builder().id(7).tourProgram("NDSGN").vehicle(Vehicle.builder().id("BUS45").capacity(45).build()).build();
        when(tours.lockForItinerary(7)).thenReturn(Optional.of(tour));
        when(departures.save(any())).thenAnswer(inv -> {
            TourDeparture d = inv.getArgument(0);
            d.setId(55);
            return d;
        });

        var start = LocalDateTime.now().plusDays(10);
        var created = service.create(TourDepartureRequest.builder()
                .tourId(7).capacity(30).departureDate(start).returnDate(start.plusDays(2)).build());

        assertEquals("DRAFT", created.getOperationalStatus());
        assertEquals("BUS45", created.getOperatingVehicleId());
        InOrder order = inOrder(adminAudit, txManager);
        order.verify(adminAudit).currentActor();
        order.verify(txManager).getTransaction(any());
        order.verify(adminAudit).record(eq(actor), eq("DEPARTURE_CREATED"), eq("OPERATIONS"),
                eq("DEPARTURE"), eq(55L), anyString(), anyString(), isNull(), isNull(), anyMap());

        when(vehicles.findById("VAN16")).thenReturn(Optional.of(Vehicle.builder().id("VAN16").capacity(16).build()));
        var explicit = service.create(TourDepartureRequest.builder()
                .tourId(7).capacity(16).vehicleId("VAN16").departureDate(start.plusDays(3)).returnDate(start.plusDays(5)).build());
        assertEquals("VAN16", explicit.getOperatingVehicleId());

        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.create(TourDepartureRequest.builder()
                .tourId(7).capacity(16).vehicleId("NOPE").departureDate(start.plusDays(6)).returnDate(start.plusDays(8)).build()))
                .getStatusCode().value());
    }

    @Test void openAndAssignVehicleEmitAdminAudit() {
        var actor = new AdminAuditEvents.Actor(7L, "admin", "SUPER_ADMIN", true);
        when(adminAudit.currentActor()).thenReturn(actor);
        var draft = departure("DRAFT", LocalDateTime.now().plusDays(2));
        when(departures.lockById(1)).thenReturn(Optional.of(draft));
        when(departures.saveAndFlush(draft)).thenReturn(draft);
        when(vehicles.findById("VAN")).thenReturn(Optional.of(Vehicle.builder().id("VAN").capacity(16).build()));

        service.open(1);
        verify(adminAudit).record(eq(actor), eq("DEPARTURE_OPENED"), eq("OPERATIONS"),
                eq("DEPARTURE"), eq(1L), eq("Chuyến SGU-TEST"), anyString(), isNull(), anyMap(), anyMap());

        service.assignVehicle(1, "VAN");
        verify(adminAudit).record(eq(actor), eq("VEHICLE_ASSIGNED"), eq("OPERATIONS"),
                eq("DEPARTURE"), eq(1L), eq("Chuyến SGU-TEST"), anyString(), isNull(), anyMap(), anyMap());
    }

    @Test void signedInCallerStillReadsClosedDeparturesOfTheirOwnHistory() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("42", "", List.of()));
        catalogue(departure("CANCELLED", LocalDateTime.now().minusDays(1)));
        assertDoesNotThrow(() -> service.getTourDepartureById(1));
    }
}
