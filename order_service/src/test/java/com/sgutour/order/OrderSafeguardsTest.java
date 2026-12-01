package com.sgutour.order;

import com.example.booking_service.config.BookingMailOutboxPublisher;
import com.example.booking_service.notification.MailProperties;
import com.example.booking_service.operations.AdminAuditEvents;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.reservation.BookingPickupService;
import com.example.booking_service.reservation.DepartureManifestService;
import com.example.booking_service.reservation.DepartureReadiness;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderSafeguardsTest {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), VN); // 10:00 VN

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager txManager;
    private BookingAccess access;
    private TourInternalClient tours;
    private AuthInternalClient auth;
    private InvoiceInternalClient invoices;
    private AdminAuditEvents auditEvents;
    private DepartureManifestService manifestService;
    private DepartureReadiness readiness;
    private BookingPickupService pickupService;

    @BeforeEach
    void setUp() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:order_safeguards_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);
        txManager = new DataSourceTransactionManager(ds);

        jdbc.execute("""
                CREATE TABLE booking (
                    id INT PRIMARY KEY,
                    account_id INT NOT NULL,
                    status VARCHAR(30) NOT NULL,
                    tour_departure_id INT NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE customer (
                    id INT PRIMARY KEY,
                    booking_id INT NOT NULL,
                    full_name VARCHAR(255) NOT NULL,
                    guardian_name VARCHAR(100),
                    guardian_phone VARCHAR(20)
                )""");
        jdbc.execute("""
                CREATE TABLE departure_manifest (
                    departure_id INT PRIMARY KEY,
                    completed_at TIMESTAMP NULL,
                    completed_by INT NULL,
                    closeout_note VARCHAR(500) NULL,
                    outcome VARCHAR(40) NULL,
                    actual_departure_at TIMESTAMP NULL,
                    confirmed_by INT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE departure_attendance (
                    departure_id INT NOT NULL,
                    customer_id INT NOT NULL,
                    status VARCHAR(20) NOT NULL,
                    updated_at TIMESTAMP NOT NULL,
                    updated_by INT NOT NULL,
                    note VARCHAR(500),
                    PRIMARY KEY (departure_id, customer_id)
                )""");
        jdbc.execute("""
                CREATE TABLE departure_guide_assignment (
                    departure_id INT PRIMARY KEY,
                    guide_account_id INT NOT NULL,
                    assigned_by INT NOT NULL,
                    assigned_at TIMESTAMP NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_reservation (
                    booking_id INT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    status VARCHAR(20) NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_pickup_snapshot (
                    booking_id INT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    address VARCHAR(300) NOT NULL,
                    landmark VARCHAR(300),
                    arrival_time TIME,
                    directions_url VARCHAR(1000),
                    confirmed_at TIMESTAMP NOT NULL,
                    meeting_point_id VARCHAR(64)
                )""");

        access = mock(BookingAccess.class);
        when(access.admin()).thenReturn(true);
        when(access.accountId()).thenReturn(1);

        tours = mock(TourInternalClient.class);
        auth = mock(AuthInternalClient.class);
        invoices = mock(InvoiceInternalClient.class);
        auditEvents = mock(AdminAuditEvents.class);

        manifestService = new DepartureManifestService(
                jdbc, access, tours, FIXED_CLOCK, auth, auditEvents, invoices, txManager);
        readiness = new DepartureReadiness(jdbc, access, tours, manifestService, FIXED_CLOCK);
        pickupService = new BookingPickupService(
                jdbc, access, tours, auth, mock(BookingMailOutboxPublisher.class),
                new ObjectMapper(), new MailProperties(), FIXED_CLOCK, txManager, manifestService, auditEvents);
    }

    @Test
    void manifestReconcilesPaidInvoiceAndRequiresExplicitConfirmDeparture() {
        // Booking 101 is CONFIRMED + PAID invoice; Booking 102 is CONFIRMED but invoice is PENDING (must be excluded)
        jdbc.update("INSERT INTO booking VALUES (101, 10, 'CONFIRMED', 50)");
        jdbc.update("INSERT INTO booking VALUES (102, 11, 'CONFIRMED', 50)");
        jdbc.update("INSERT INTO customer VALUES (1, 101, 'Nguyen Van A', NULL, NULL)");
        jdbc.update("INSERT INTO customer VALUES (2, 102, 'Tran Thi B', NULL, NULL)");

        when(invoices.getInvoicesBatch(List.of(101, 102))).thenReturn(List.of(
                Map.of("bookingId", 101, "status", "PAID"),
                Map.of("bookingId", 102, "status", "PENDING")));
        when(tours.getDeparture(50)).thenReturn(Map.of(
                "departure_date", "2026-11-28T09:00:00",
                "return_date", "2026-11-30T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-050",
                "meeting_points", List.of(Map.of(
                        "confirmationKey", "mp-key-1",
                        "address", "273 An Duong Vuong",
                        "arrivalTime", "08:30:00"))));

        // Past 09:00 without confirm-departure -> OVERDUE_UNCONFIRMED, only paid passenger #1 included
        DepartureManifestService.Manifest before = manifestService.get(50);
        assertThat(before.phase()).isEqualTo(DepartureManifestService.Phase.OVERDUE_UNCONFIRMED);
        assertThat(before.passengers()).extracting(DepartureManifestService.Passenger::bookingId)
                .containsExactly(101);

        // Explicit late confirm-departure transitions to IN_PROGRESS and writes audit record
        var actualDeparture = LocalDateTime.of(2026, 11, 28, 9, 10);
        DepartureManifestService.Manifest after = manifestService.confirmDeparture(50, actualDeparture, "Xe xuất bến trễ 10 phút");
        assertThat(after.phase()).isEqualTo(DepartureManifestService.Phase.IN_PROGRESS);
        assertThat(after.actualDepartureAt()).isEqualTo(actualDeparture);
        assertThat(after.confirmedBy()).isEqualTo(1);
        verify(auditEvents).record(any(), eq("DEPARTURE_CONFIRMED"), eq("DEPARTURE"), eq(50), any(),
                eq("Xác nhận xuất phát"), eq("Xe xuất bến trễ 10 phút"), any(), any());
    }

    @Test
    void actionInboxAndPickupDetectOverdueUnconfirmedAndRecreatedMeetingPoint() {
        jdbc.update("INSERT INTO booking VALUES (201, 20, 'CONFIRMED', 60)");
        jdbc.update("INSERT INTO customer VALUES (10, 201, 'Le Van C', NULL, NULL)");
        // Customer previously confirmed old meeting point key "mp-old-key"
        jdbc.update("""
                INSERT INTO booking_pickup_snapshot
                    (booking_id, departure_id, address, landmark, arrival_time, directions_url, confirmed_at, meeting_point_id)
                VALUES (201, 60, '273 An Duong Vuong', 'Cong chinh', '08:00:00', NULL, '2026-11-27 12:00:00', 'mp-old-key')
                """);

        when(invoices.getInvoicesBatch(List.of(201))).thenReturn(List.of(
                Map.of("bookingId", 201, "status", "PAID")));
        // Meeting point was deleted & recreated with a new confirmationKey "mp-recreated-key"
        List<Map<String, Object>> meetingPoints = List.of(Map.of(
                "confirmationKey", "mp-recreated-key",
                "address", "273 An Duong Vuong",
                "landmark", "Cong chinh",
                "arrivalTime", "08:00:00"));
        when(tours.reportDepartures()).thenReturn(List.of(Map.of(
                "id", 60,
                "tourId", 5,
                "code", "SGU-060",
                "title", "Da Lat 3N2D",
                "departure", "2026-11-28T09:00:00",
                "operationalStatus", "OPEN",
                "vehicleCapacity", 0,
                "meeting_points", meetingPoints)));
        when(tours.getDeparture(60)).thenReturn(Map.of(
                "tour_title", "Da Lat 3N2D",
                "departure_date", "2026-11-28T09:00:00",
                "operational_status", "OPEN",
                "meeting_points", meetingPoints));

        // Action Inbox ("Vận hành chuyến") reports OVERDUE_UNCONFIRMED, MISSING_GUIDE, MISSING_VEHICLE, NEEDS_RECONFIRMATION
        DepartureReadiness.Page page = readiness.alerts(0, 20, null, null);
        assertThat(page.items()).extracting(DepartureReadiness.Alert::issue)
                .contains(
                        DepartureReadiness.Issue.OVERDUE_UNCONFIRMED,
                        DepartureReadiness.Issue.MISSING_GUIDE,
                        DepartureReadiness.Issue.MISSING_VEHICLE,
                        DepartureReadiness.Issue.NEEDS_RECONFIRMATION);

        // BookingPickupService also flags NEEDS_RECONFIRMATION for the customer booking
        BookingPickupService.Choices choices = pickupService.adminOptions(201);
        assertThat(choices.pickupStatus()).isEqualTo(BookingPickupService.PickupStatus.NEEDS_RECONFIRMATION);
        assertThat(choices.selectedKey()).isNull();
    }
}
