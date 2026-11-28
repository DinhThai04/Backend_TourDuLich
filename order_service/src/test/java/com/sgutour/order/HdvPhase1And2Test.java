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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HdvPhase1And2Test {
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
                "jdbc:h2:mem:hdv_p12_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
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
                CREATE TABLE departure_guide_lock (
                    guide_id INT PRIMARY KEY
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
        tours = mock(TourInternalClient.class);
        auth = mock(AuthInternalClient.class);
        invoices = mock(InvoiceInternalClient.class);

        manifestService = new DepartureManifestService(
                jdbc, access, tours, CLOCK, auth, mock(AdminAuditEvents.class), invoices, txManager);
        readiness = new DepartureReadiness(jdbc, access, tours, manifestService, auth, CLOCK);
    }

    @Test
    void phase11_permissionMatrixDecouplesFromSuperAdminAndReturns404ForUnassignedGuide() {
        when(tours.getDeparture(10)).thenReturn(Map.of(
                "departure_date", "2026-12-05T08:00:00",
                "return_date", "2026-12-07T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-010"));
        when(tours.reportDepartures()).thenReturn(List.of());
        jdbc.update("INSERT INTO departure_trip_report VALUES (10, 77, 'SUBMITTED', 'Tot', NULL, 'Ban giao', '2026-11-28 08:00:00', NULL, NULL, NULL)");

        // 1. Dispatcher with DEPARTURES_OPERATE (NOT SGU_SUPER_ADMIN) can read manifest & alerts, but CANNOT review report
        when(access.accountId()).thenReturn(50);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);
        when(access.can("TRIP_REPORTS_REVIEW")).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(false);

        assertThat(manifestService.get(10).phase()).isEqualTo(DepartureManifestService.Phase.SCHEDULED);
        assertThat(readiness.alerts(0, 20, null, null).total()).isZero();
        assertThatThrownBy(() -> manifestService.review(10, true, "OK"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 2. Reviewer with TRIP_REPORTS_REVIEW can review report & view alerts, but CANNOT assign guides
        when(access.can("DEPARTURES_OPERATE")).thenReturn(false);
        when(access.can("TRIP_REPORTS_REVIEW")).thenReturn(true);
        assertThat(manifestService.review(10, true, "Approved").status()).isEqualTo("APPROVED");
        assertThatThrownBy(() -> manifestService.assign(10, 77, false, null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 3. Non-assigned guide with TOUR_GUIDE_OPERATE gets 404 (not 403)
        when(access.accountId()).thenReturn(99);
        when(access.can("TRIP_REPORTS_REVIEW")).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);
        assertThatThrownBy(() -> manifestService.get(10))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        // 4. Plain customer gets 403
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(false);
        assertThatThrownBy(() -> manifestService.get(10))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void phase14_guideCannotViewPassengerDetailsOrPhonesAfter7DaysPostCompletion() {
        jdbc.update("INSERT INTO booking VALUES (1, 10, 'CONFIRMED', 20)");
        jdbc.update("INSERT INTO booking_reservation VALUES (1, 20, 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (100, 1, 'Passenger Secret', NULL, NULL)");
        // Completed 8 days ago (2026-11-20 08:00 vs now 2026-11-28 10:00)
        jdbc.update("INSERT INTO departure_manifest VALUES (20, '2026-11-20 08:00:00', 1, 'Done', 'COMPLETED', '2026-11-18 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (20, 77, 1, '2026-11-10 08:00:00', 'ACKNOWLEDGED', '2026-11-11 08:00:00', NULL)");

        when(tours.getDeparture(20)).thenReturn(Map.of(
                "departure_date", "2026-11-18T08:00:00",
                "return_date", "2026-11-20T07:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-020"));

        // Assigned guide (not operator) -> passenger list redacted & contacts empty
        when(access.accountId()).thenReturn(77);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);

        var guideView = manifestService.get(20);
        assertThat(guideView.passengerDetailsRestricted()).isTrue();
        assertThat(guideView.passengers()).isEmpty();
        assertThat(manifestService.contacts(20)).isEmpty();
        verify(auth, never()).getUsersBatch(any());

        // Operator still sees full manifest
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);
        var opView = manifestService.get(20);
        assertThat(opView.passengerDetailsRestricted()).isFalse();
        assertThat(opView.passengers()).hasSize(1);
    }

    @Test
    void phase22_guideAcknowledgeDeclineValidationAnd24hGuard() {
        when(access.accountId()).thenReturn(1);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);

        when(tours.getDeparture(30)).thenReturn(Map.of(
                "departure_date", "2026-12-05T08:00:00",
                "return_date", "2026-12-07T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-030"));
        when(tours.getDeparture(31)).thenReturn(Map.of(
                "departure_date", "2026-12-05T09:00:00",
                "return_date", "2026-12-07T19:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-031"));
        when(tours.getDeparture(32)).thenReturn(Map.of(
                "departure_date", "2026-11-28T20:00:00", // 10 hours away (< 24h)
                "return_date", "2026-11-30T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-032"));

        // Block ON_LEAVE guide
        when(auth.getUserStatus(eq(77L), any(), any())).thenReturn(Map.of(
                "status", "ACTIVE", "tourGuide", true, "availabilityStatus", "ON_LEAVE", "licenseValid", true));
        assertThatThrownBy(() -> manifestService.assign(30, 77, false, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("ON_LEAVE");

        // Block expired license without override
        when(auth.getUserStatus(eq(77L), any(), any())).thenReturn(Map.of(
                "status", "ACTIVE", "tourGuide", true, "availabilityStatus", "ACTIVE", "licenseValid", false));
        assertThatThrownBy(() -> manifestService.assign(30, 77, false, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("GUIDE_LICENSE_EXPIRED");

        // Block unavailability overlap
        when(auth.getUserStatus(eq(77L), any(), any())).thenReturn(Map.of(
                "status", "ACTIVE", "tourGuide", true, "availabilityStatus", "ACTIVE",
                "licenseValid", true, "hasUnavailabilityOverlap", true));
        assertThatThrownBy(() -> manifestService.assign(30, 77, false, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("GUIDE_UNAVAILABLE");

        // Valid guide assigned -> status ASSIGNED
        when(auth.getUserStatus(eq(77L), any(), any())).thenReturn(Map.of(
                "status", "ACTIVE", "tourGuide", true, "availabilityStatus", "ACTIVE",
                "licenseValid", true, "hasUnavailabilityOverlap", false, "licenseExpiry", "2026-12-20"));
        var assigned = manifestService.assign(30, 77, false, null);
        assertThat(assigned.guideAccountId()).isEqualTo(77);
        assertThat(assigned.guideAssignmentStatus()).isEqualTo("ASSIGNED");

        // Guide acknowledges then declines
        when(access.accountId()).thenReturn(77);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);
        var acked = manifestService.acknowledgeGuide(30);
        assertThat(acked.guideAssignmentStatus()).isEqualTo("ACKNOWLEDGED");

        var declined = manifestService.declineGuide(30, "Co viec gia dinh dot xuat");
        assertThat(declined.guideAssignmentStatus()).isEqualTo("DECLINED");
        assertThat(declined.guideDeclineReason()).isEqualTo("Co viec gia dinh dot xuat");

        // DECLINED assignment is ignored by overlap / departure_guide_lock -> guide 77 can be assigned to overlapping trip 31
        when(access.accountId()).thenReturn(1);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);
        var assigned31 = manifestService.assign(31, 77, false, null);
        assertThat(assigned31.guideAccountId()).isEqualTo(77);

        // Changing/unassigning within 24h requires reason
        manifestService.assign(32, 77, true, "Initial assign");
        assertThatThrownBy(() -> manifestService.assign(32, null, false, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("24 giờ");
        var unassigned32 = manifestService.assign(32, null, false, "HDV bi om dot xuat");
        assertThat(unassigned32.guideAccountId()).isNull();
    }

    @Test
    void phase23_assignedSummaryUsesSingleBatchCallNoNPlusOneAndFiltersScopes() {
        jdbc.update("INSERT INTO departure_manifest VALUES (41, NULL, NULL, NULL, NULL, NULL, NULL)");
        jdbc.update("INSERT INTO departure_manifest VALUES (42, NULL, NULL, NULL, NULL, '2026-11-28 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_manifest VALUES (43, '2026-11-25 18:00:00', 1, 'OK', 'COMPLETED', '2026-11-23 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (41, 77, 1, '2026-11-20 08:00:00', 'ASSIGNED', NULL, NULL)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (42, 77, 1, '2026-11-21 08:00:00', 'ACKNOWLEDGED', '2026-11-21 09:00:00', NULL)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (43, 77, 1, '2026-11-15 08:00:00', 'ACKNOWLEDGED', '2026-11-16 08:00:00', NULL)");
        jdbc.update("INSERT INTO booking VALUES (10, 1, 'CONFIRMED', 41)");
        jdbc.update("INSERT INTO customer VALUES (100, 10, 'Guest 1', NULL, NULL)");

        when(access.accountId()).thenReturn(77);
        when(access.admin()).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);

        when(tours.getDeparturesBatch(any())).thenReturn(List.of(
                Map.of("departureId", 41, "tourId", 1, "tourCode", "T1", "tourName", "Upcoming Tour",
                        "startAt", "2026-12-05T08:00:00", "endAt", "2026-12-07T18:00:00", "status", "OPEN"),
                Map.of("departureId", 42, "tourId", 2, "tourCode", "T2", "tourName", "Active Tour",
                        "startAt", "2026-11-28T08:00:00", "endAt", "2026-11-30T18:00:00", "status", "OPEN"),
                Map.of("departureId", 43, "tourId", 3, "tourCode", "T3", "tourName", "Completed Tour",
                        "startAt", "2026-11-23T08:00:00", "endAt", "2026-11-25T17:00:00", "status", "OPEN")));

        var upcoming = manifestService.assignedSummary("upcoming", 0, 20);
        assertThat(upcoming.total()).isEqualTo(1);
        assertThat(upcoming.items().getFirst().departureId()).isEqualTo(41);
        assertThat(upcoming.items().getFirst().passengerCount()).isEqualTo(1);

        var active = manifestService.assignedSummary("active", 0, 20);
        assertThat(active.total()).isEqualTo(1);
        assertThat(active.items().getFirst().departureId()).isEqualTo(42);

        var completed = manifestService.assignedSummary("completed", 0, 20);
        assertThat(completed.total()).isEqualTo(1);
        assertThat(completed.items().getFirst().departureId()).isEqualTo(43);

        // Strictly 1 batch Feign call per assignedSummary() invocation (3 calls total for 3 invocations), ZERO getDeparture() calls!
        verify(tours, times(3)).getDeparturesBatch(any());
        verify(tours, never()).getDeparture(anyInt());
    }

    @Test
    void phase25_departureReadinessEmitsAllSixNewAlertTypes() {
        when(access.accountId()).thenReturn(1);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);

        // Dep 61: GUIDE_DECLINED (+ MISSING_GUIDE)
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (61, 71, 1, '2026-11-20 08:00:00', 'DECLINED', '2026-11-27 08:00:00', 'Ban')");
        // Dep 62: GUIDE_UNACKNOWLEDGED (<=48h) + GUIDE_LICENSE_EXPIRING (<=30d)
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (62, 72, 1, '2026-11-20 08:00:00', 'ASSIGNED', NULL, NULL)");
        // Dep 63: INCIDENT_REPORTED + REPORT_PENDING_REVIEW
        jdbc.update("INSERT INTO departure_manifest VALUES (63, NULL, NULL, NULL, NULL, '2026-11-27 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_trip_report VALUES (63, 73, 'SUBMITTED', 'Summary', 'Xe no lop', 'Handover', '2026-11-28 09:00:00', NULL, NULL, NULL)");
        // Dep 64: REPORT_OVERDUE (AWAITING_CLOSEOUT > 6h without SUBMITTED report; returnDate was 2026-11-28T02:00, now 10:00 = +8h)
        jdbc.update("INSERT INTO departure_manifest VALUES (64, NULL, NULL, NULL, NULL, '2026-11-26 08:00:00', 1)");

        when(tours.reportDepartures()).thenReturn(List.of(
                Map.of("id", 61, "tourId", 1, "code", "D61", "title", "T61",
                        "departure", "2026-12-01T08:00:00", "returnDate", "2026-12-03T18:00:00",
                        "operationalStatus", "OPEN", "vehicleCapacity", 30),
                Map.of("id", 62, "tourId", 1, "code", "D62", "title", "T62",
                        "departure", "2026-11-29T12:00:00", "returnDate", "2026-12-01T18:00:00",
                        "operationalStatus", "OPEN", "vehicleCapacity", 30),
                Map.of("id", 63, "tourId", 1, "code", "D63", "title", "T63",
                        "departure", "2026-11-27T08:00:00", "returnDate", "2026-11-28T08:00:00",
                        "operationalStatus", "OPEN", "vehicleCapacity", 30),
                Map.of("id", 64, "tourId", 1, "code", "D64", "title", "T64",
                        "departure", "2026-11-26T08:00:00", "returnDate", "2026-11-28T02:00:00",
                        "operationalStatus", "OPEN", "vehicleCapacity", 30)));
        when(auth.getTourGuidesBatch(any())).thenReturn(List.of(
                Map.of("userId", 72, "availabilityStatus", "ACTIVE", "licenseExpiry", "2026-12-15")));

        var page = readiness.alerts(0, 50, null, null);
        assertThat(page.items()).extracting(DepartureReadiness.Alert::issue)
                .contains(
                        DepartureReadiness.Issue.GUIDE_DECLINED,
                        DepartureReadiness.Issue.MISSING_GUIDE,
                        DepartureReadiness.Issue.GUIDE_UNACKNOWLEDGED,
                        DepartureReadiness.Issue.GUIDE_LICENSE_EXPIRING,
                        DepartureReadiness.Issue.INCIDENT_REPORTED,
                        DepartureReadiness.Issue.REPORT_PENDING_REVIEW,
                        DepartureReadiness.Issue.REPORT_OVERDUE);
    }
}
