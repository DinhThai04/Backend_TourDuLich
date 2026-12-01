package com.sgutour.order;

import com.example.booking_service.operations.AdminAuditEvents;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.reservation.DepartureManifestService;
import com.example.booking_service.reservation.DepartureReadiness;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 1.0 specification tests:
 * (a) Boarding check-in when phase = OVERDUE_UNCONFIRMED (updated to allow late check-in with note while keeping warning)
 * (b) INFANT/TODDLER attendance requirement at closeout (required to reach terminal state)
 * (c) DepartureReadiness detects assigned guide who became invalid (INACTIVE/ON_LEAVE) via batch auth lookup
 */
class HdvPhase1SpecTest {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), VN); // 10:00 VN

    private JdbcTemplate jdbc;
    private BookingAccess access;
    private TourInternalClient tours;
    private AuthInternalClient auth;
    private InvoiceInternalClient invoices;
    private DepartureManifestService manifestService;
    private DepartureReadiness readiness;

    @BeforeEach
    void setUp() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:hdv_spec_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);
        var txManager = new DataSourceTransactionManager(ds);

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
                    booking_type VARCHAR(20) NOT NULL DEFAULT 'ADULT',
                    guardian_name VARCHAR(100),
                    guardian_phone VARCHAR(20)
                )""");
        jdbc.execute("""
                CREATE TABLE booking_reservation (
                    booking_id INT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    status VARCHAR(20) NOT NULL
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
                    assigned_at TIMESTAMP NOT NULL,
                    status VARCHAR(20) NOT NULL DEFAULT 'ASSIGNED',
                    responded_at TIMESTAMP NULL,
                    decline_reason VARCHAR(500) NULL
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
        jdbc.execute("""
                CREATE TABLE departure_operation_event (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    actor_id INT NOT NULL,
                    action VARCHAR(40) NOT NULL,
                    note VARCHAR(1000),
                    created_at TIMESTAMP NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE departure_trip_report (
                    departure_id INT PRIMARY KEY,
                    guide_id INT NOT NULL,
                    status VARCHAR(24) NOT NULL,
                    summary VARCHAR(2000) NOT NULL,
                    incident_note VARCHAR(1000),
                    handover_note VARCHAR(1000),
                    submitted_at TIMESTAMP NULL,
                    reviewed_by INT NULL,
                    reviewed_at TIMESTAMP NULL,
                    admin_comment VARCHAR(500)
                )""");

        access = mock(BookingAccess.class);
        when(access.admin()).thenReturn(true);
        when(access.accountId()).thenReturn(1);

        tours = mock(TourInternalClient.class);
        auth = mock(AuthInternalClient.class);
        invoices = mock(InvoiceInternalClient.class);

        manifestService = new DepartureManifestService(
                jdbc, access, tours, CLOCK, auth, mock(AdminAuditEvents.class), invoices, txManager);
        readiness = new DepartureReadiness(jdbc, access, tours, manifestService, auth, CLOCK);
    }

    @Test
    void specA_lateBoardingInOverdueUnconfirmedRequiresNoteAndKeepsWarningPhase() {
        jdbc.update("INSERT INTO booking VALUES (1, 10, 'CONFIRMED', 50)");
        jdbc.update("INSERT INTO booking_reservation VALUES (1, 50, 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (100, 1, 'Adult A', 'ADULT', NULL, NULL)");
        when(tours.getDeparture(50)).thenReturn(Map.of(
                "departure_date", "2026-11-28T09:00:00",
                "return_date", "2026-11-30T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-050"));

        // Blank note is rejected during OVERDUE_UNCONFIRMED
        assertThatThrownBy(() -> manifestService.mark(50, 100, DepartureManifestService.Attendance.BOARDED, "  "))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        // Non-blank note succeeds for late check-in while preserving OVERDUE_UNCONFIRMED warning
        var updated = manifestService.mark(50, 100, DepartureManifestService.Attendance.BOARDED, "Khach len xe tre 10 phut");
        assertThat(updated.phase()).isEqualTo(DepartureManifestService.Phase.OVERDUE_UNCONFIRMED);
        assertThat(updated.passengers().getFirst().status()).isEqualTo(DepartureManifestService.Attendance.BOARDED);
        assertThat(updated.passengers().getFirst().note()).isEqualTo("Khach len xe tre 10 phut");
    }

    @Test
    void specB_infantAndToddlerRequireTerminalAttendanceAtCloseout() {
        jdbc.update("INSERT INTO booking VALUES (2, 10, 'CONFIRMED', 51)");
        jdbc.update("INSERT INTO booking_reservation VALUES (2, 51, 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (201, 2, 'Adult B', 'ADULT', NULL, NULL)");
        jdbc.update("INSERT INTO customer VALUES (202, 2, 'Infant B', 'INFANT', 'Adult B', '0901234567')");
        jdbc.update("INSERT INTO customer VALUES (203, 2, 'Toddler B', 'TODDLER', 'Adult B', '0901234567')");
        jdbc.update("INSERT INTO departure_manifest VALUES (51, NULL, NULL, NULL, NULL, '2026-11-26 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_attendance VALUES (51, 201, 'RETURNED', '2026-11-27 18:00:00', 1, NULL)");

        when(tours.getDeparture(51)).thenReturn(Map.of(
                "departure_date", "2026-11-26T08:00:00",
                "return_date", "2026-11-27T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-051"));

        assertThat(manifestService.get(51).passengers()).hasSize(3);
        assertThatThrownBy(() -> manifestService.complete(51, "Force close", true))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void specC_readinessFlagsMissingGuideWhenAssignedGuideBecomesInactive() {
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (52, 77, 1, '2026-11-20 10:00:00', 'ACKNOWLEDGED', '2026-11-21 10:00:00', NULL)");
        when(tours.reportDepartures()).thenReturn(List.of(Map.of(
                "id", 52, "tourId", 1, "code", "SGU-052", "title", "Tour 52",
                "departure", "2026-11-30T08:00:00",
                "operationalStatus", "OPEN", "vehicleCapacity", 30)));
        when(auth.getTourGuidesBatch(any())).thenReturn(List.of(Map.of(
                "userId", 77, "availabilityStatus", "INACTIVE")));

        DepartureReadiness.Page page = readiness.alerts(0, 20, null, null);
        assertThat(page.items()).extracting(DepartureReadiness.Alert::issue)
                .contains(DepartureReadiness.Issue.MISSING_GUIDE);
    }
}
