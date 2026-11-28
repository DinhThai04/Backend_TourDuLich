package com.sgutour.order;

import com.example.booking_service.advice.ReviewEligibilityService;
import com.example.booking_service.operations.AdminAuditEvents;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.PaymentInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.reservation.DepartureIncidentService;
import com.example.booking_service.reservation.DepartureManifestService;
import com.example.booking_service.reservation.DepartureReadiness;
import com.example.booking_service.reservation.DepartureUpdatedNotificationConsumer;
import com.example.booking_service.reservation.GuideOperationsService;
import com.example.booking_service.reservation.TicketQrService;
import com.example.booking_service.reservation.UserNotificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Strict acceptance tests for:
 * - DEF-001 (GuideOperationsService schedule returns guideAccountId, DECLINED rows, and unassigned open departures)
 * - Full continuous HDV lifecycle (assign -> acknowledge -> manual + QR batch check-in -> confirm departure
 *   -> HIGH incident -> resolve -> return attendance -> submit report -> REVISION_REQUESTED -> resubmit
 *   -> APPROVED -> COMPLETED -> ReviewEligibility RETURNED eligible / NO_SHOW ineligible)
 * - Notification creation across all 6 business events
 * - Audit / departure_operation_event trail verification
 * - 4-role RBAC matrix (SGU_SUPER_ADMIN, Điều hành viên, assigned HDV, non-assigned HDV -> 404, customer -> 403)
 */
class HdvFullLifecycleAndAuditTest {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager txManager;
    private BookingAccess access;
    private TourInternalClient tours;
    private AuthInternalClient auth;
    private PaymentInternalClient payments;
    private InvoiceInternalClient invoices;
    private ObjectMapper json;

    @BeforeEach
    void setUp() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:hdv_full_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);
        txManager = new DataSourceTransactionManager(ds);
        json = new ObjectMapper();

        jdbc.execute("""
                CREATE TABLE booking (
                    id INT PRIMARY KEY,
                    account_id INT NOT NULL,
                    status VARCHAR(30) NOT NULL,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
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
                    departure_at TIMESTAMP NULL,
                    status VARCHAR(20) NOT NULL,
                    expires_at TIMESTAMP NULL,
                    reminder_one_at TIMESTAMP NULL,
                    reminder_two_at TIMESTAMP NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_change (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    booking_id INT NOT NULL,
                    active_key TINYINT,
                    applied_at TIMESTAMP NULL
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
                    method VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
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
        jdbc.execute("""
                CREATE TABLE departure_incident (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    reported_by INT NOT NULL,
                    severity VARCHAR(16) NOT NULL,
                    category VARCHAR(40) NOT NULL,
                    title VARCHAR(200) NOT NULL,
                    description VARCHAR(2000) NOT NULL,
                    status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
                    resolved_by INT NULL,
                    resolved_at TIMESTAMP NULL,
                    resolution_note VARCHAR(1000),
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE user_notification (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    user_id INT NOT NULL,
                    type VARCHAR(50) NOT NULL,
                    title VARCHAR(200) NOT NULL,
                    body VARCHAR(1000) NOT NULL,
                    entity_type VARCHAR(40),
                    entity_id INT,
                    action_url VARCHAR(300),
                    read_at TIMESTAMP NULL,
                    created_at TIMESTAMP NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_outbox (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    event_id VARCHAR(36) NOT NULL,
                    event_type VARCHAR(120) NOT NULL,
                    aggregate_type VARCHAR(80) NOT NULL,
                    aggregate_id VARCHAR(80) NOT NULL,
                    aggregate_version INT NOT NULL,
                    payload CLOB NOT NULL,
                    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
                    attempts INT NOT NULL DEFAULT 0,
                    available_at TIMESTAMP NOT NULL,
                    created_at TIMESTAMP NOT NULL
                )""");

        access = mock(BookingAccess.class);
        tours = mock(TourInternalClient.class);
        auth = mock(AuthInternalClient.class);
        payments = mock(PaymentInternalClient.class);
        invoices = mock(InvoiceInternalClient.class);
    }

    private void actAsDispatcher(int userId) {
        when(access.accountId()).thenReturn(userId);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);
        when(access.can("TRIP_REPORTS_REVIEW")).thenReturn(true);
        when(access.can("GUIDES_READ")).thenReturn(true);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(false);
    }

    private void actAsGuide(int userId) {
        when(access.accountId()).thenReturn(userId);
        when(access.admin()).thenReturn(false);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(false);
        when(access.can("TRIP_REPORTS_REVIEW")).thenReturn(false);
        when(access.can("GUIDES_READ")).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);
    }

    @Test
    void def001_scheduleIncludesGuideAccountIdDeclinedAndUnassignedOpenDepartures() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), VN);
        var guideOps = new GuideOperationsService(jdbc, access, tours, auth, clock);

        jdbc.update("INSERT INTO departure_guide_assignment VALUES (972, 77, 1, '2026-11-20 08:00:00', 'ACKNOWLEDGED', '2026-11-21 08:00:00', NULL)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (976, 78, 1, '2026-11-20 08:00:00', 'DECLINED', '2026-11-21 09:00:00', 'Ban viec')");

        actAsDispatcher(50);
        when(tours.getDeparturesBatch(any())).thenReturn(List.of(
                Map.of("departureId", 972, "tourId", 1, "tourCode", "SGU-972", "tourName", "Da Lat",
                        "startAt", "2026-11-28T09:00:00", "endAt", "2026-11-30T18:00:00", "status", "OPEN"),
                Map.of("departureId", 976, "tourId", 2, "tourCode", "SGU-976", "tourName", "Phu Quoc",
                        "startAt", "2026-12-02T08:00:00", "endAt", "2026-12-04T18:00:00", "status", "OPEN")));
        when(tours.reportDepartures()).thenReturn(List.of(
                Map.of("id", 971, "tourId", 3, "code", "SGU-971", "title", "Nha Trang",
                        "departure", "2026-12-01T08:00:00", "returnDate", "2026-12-03T18:00:00", "operationalStatus", "OPEN")));
        when(auth.getTourGuidesBatch(any())).thenReturn(List.of(
                Map.of("userId", 77, "guideCode", "HDV-0001", "fullName", "Nguyen Minh An"),
                Map.of("userId", 78, "guideCode", "HDV-0002", "fullName", "Tran Quoc Binh")));

        var schedule = guideOps.schedule(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 10));
        assertThat(schedule).hasSize(3);

        var assigned = schedule.stream().filter(s -> s.departureId() == 972).findFirst().orElseThrow();
        assertThat(assigned.guideAccountId()).isEqualTo(77);
        assertThat(assigned.guideName()).isEqualTo("Nguyen Minh An");
        assertThat(assigned.guideCode()).isEqualTo("HDV-0001");
        assertThat(assigned.assignmentStatus()).isEqualTo("ACKNOWLEDGED");

        var declined = schedule.stream().filter(s -> s.departureId() == 976).findFirst().orElseThrow();
        assertThat(declined.guideAccountId()).isEqualTo(78);
        assertThat(declined.assignmentStatus()).isEqualTo("DECLINED");

        var unassigned = schedule.stream().filter(s -> s.departureId() == 971).findFirst().orElseThrow();
        assertThat(unassigned.guideAccountId()).isNull();
        assertThat(unassigned.assignmentStatus()).isNull();
    }

    @Test
    void fullContinuousLifecycleNotificationsAuditAndReviewEligibility() {
        // Departure 100: 2026-11-28 08:00 -> 2026-11-28 18:00
        // Seed 2 confirmed paid bookings:
        // - Booking 1 (customer account 10, passenger 101): will be BOARDED via QR -> RETURNED -> eligible for review
        // - Booking 2 (customer account 11, passenger 102): will be NO_SHOW -> NOT eligible for review
        jdbc.update("INSERT INTO booking (id, account_id, status, tour_departure_id) VALUES (1, 10, 'CONFIRMED', 100)");
        jdbc.update("INSERT INTO booking (id, account_id, status, tour_departure_id) VALUES (2, 11, 'CONFIRMED', 100)");
        jdbc.update("INSERT INTO booking_reservation (booking_id, departure_id, departure_at, status) VALUES (1, 100, '2026-11-28 08:00:00', 'PAID')");
        jdbc.update("INSERT INTO booking_reservation (booking_id, departure_id, departure_at, status) VALUES (2, 100, '2026-11-28 08:00:00', 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (101, 1, 'Khach Return', NULL, NULL)");
        jdbc.update("INSERT INTO customer VALUES (102, 2, 'Khach NoShow', NULL, NULL)");

        when(tours.getDeparture(100)).thenReturn(Map.of(
                "tour_id", 7, "tour_title", "Da Lat 1N",
                "departure_date", "2026-11-28T08:00:00",
                "return_date", "2026-11-28T18:00:00",
                "operational_status", "OPEN", "tour_code", "SGU-100"));
        when(auth.getUserStatus(eq(77L), any(), any())).thenReturn(Map.of(
                "status", "ACTIVE", "tourGuide", true, "availabilityStatus", "ACTIVE", "licenseValid", true));

        // T1: 07:00 VN (BOARDING window) -> assign, acknowledge, QR batch board + confirm departure
        Clock boardingClock = Clock.fixed(Instant.parse("2026-11-28T00:00:00Z"), VN); // 07:00 VN
        var notif1 = new UserNotificationService(jdbc, access, boardingClock);
        var manifest1 = new DepartureManifestService(jdbc, access, tours, boardingClock, auth, mock(AdminAuditEvents.class), invoices, txManager);
        manifest1.setUserNotifications(notif1);
        manifest1.setObjectMapper(json);

        actAsDispatcher(50);
        manifest1.assign(100, 77, false, null);

        actAsGuide(77);
        manifest1.acknowledgeGuide(100);

        // QR token issued by customer 10, resolved & batch boarded by guide 77
        var qr1 = new TicketQrService(jdbc, access, manifest1, json, boardingClock, "test-secret-32-chars-minimum-001");
        when(access.accountId()).thenReturn(10);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(false);
        String token = qr1.issueToken(1).token();

        actAsGuide(77);
        var resolved = qr1.resolve(100, token);
        assertThat(resolved.bookingId()).isEqualTo(1);
        manifest1.markBatch(100, 1, List.of(101), DepartureManifestService.Attendance.BOARDED, "QR", null);

        // T2: 08:05 VN -> confirm departure, mark passenger 102 NO_SHOW, report HIGH incident & resolve it
        Clock activeClock = Clock.fixed(Instant.parse("2026-11-28T01:05:00Z"), VN); // 08:05 VN
        var notif2 = new UserNotificationService(jdbc, access, activeClock);
        var manifest2 = new DepartureManifestService(jdbc, access, tours, activeClock, auth, mock(AdminAuditEvents.class), invoices, txManager);
        manifest2.setUserNotifications(notif2);
        manifest2.setObjectMapper(json);
        var incidents2 = new DepartureIncidentService(jdbc, access, notif2, json, activeClock, txManager);

        actAsGuide(77);
        assertThat(manifest2.confirmDeparture(100, null, null).phase()).isEqualTo(DepartureManifestService.Phase.IN_PROGRESS);
        manifest2.mark(100, 102, DepartureManifestService.Attendance.NO_SHOW, "Khach khong den diem don");
        var inc = incidents2.create(100, DepartureIncidentService.Severity.HIGH,
                DepartureIncidentService.Category.VEHICLE, "Xe hong dieu hoa", "Can doi xe du phong");

        // Dispatcher sees HIGH incident in readiness & resolves it (notifies guide 77)
        actAsDispatcher(50);
        var readiness2 = new DepartureReadiness(jdbc, access, tours, manifest2, auth, activeClock);
        when(tours.reportDepartures()).thenReturn(List.of(Map.of(
                "id", 100, "tourId", 7, "code", "SGU-100", "title", "Da Lat 1N",
                "departure", "2026-11-28T08:00:00", "returnDate", "2026-11-28T18:00:00",
                "operationalStatus", "OPEN", "vehicleCapacity", 30)));
        assertThat(readiness2.alerts(0, 20, null, null).items())
                .extracting(DepartureReadiness.Alert::issue)
                .contains(DepartureReadiness.Issue.INCIDENT_REPORTED);
        incidents2.update(100, inc.id(), DepartureIncidentService.Status.RESOLVED, "Da doi xe moi");

        // Catalog update event also notifies guide 77
        new DepartureUpdatedNotificationConsumer(jdbc, notif2, json)
                .handlePayload("{\"payload\":{\"departureId\":100,\"changeType\":\"MEETING_POINT_UPDATED\"}}");

        // T3: 18:30 VN (AWAITING_CLOSEOUT) -> return attendance -> submit report -> REVISION_REQUESTED -> resubmit -> APPROVED -> COMPLETED
        Clock closeoutClock = Clock.fixed(Instant.parse("2026-11-28T11:30:00Z"), VN); // 18:30 VN
        var notif3 = new UserNotificationService(jdbc, access, closeoutClock);
        var manifest3 = new DepartureManifestService(jdbc, access, tours, closeoutClock, auth, mock(AdminAuditEvents.class), invoices, txManager);
        manifest3.setUserNotifications(notif3);
        manifest3.setObjectMapper(json);

        actAsGuide(77);
        manifest3.mark(100, 101, DepartureManifestService.Attendance.RETURNED, null);
        assertThat(manifest3.saveReport(100, true, "Chuyen di an toan", "Da doi xe", "Ban giao du khach").status())
                .isEqualTo("SUBMITTED");

        actAsDispatcher(50);
        assertThat(manifest3.review(100, false, "Bo sung chi tiet bien so xe").status())
                .isEqualTo("REVISION_REQUESTED");

        actAsGuide(77);
        assertThat(manifest3.saveReport(100, true, "Chuyen di an toan (bien so 51B-12345)", "Da doi xe", "Ban giao du khach").status())
                .isEqualTo("SUBMITTED");

        actAsDispatcher(50);
        assertThat(manifest3.review(100, true, "Dat yeu cau").status()).isEqualTo("APPROVED");
        assertThat(manifest3.complete(100, "Chot chuyen hoan tat", false).phase())
                .isEqualTo(DepartureManifestService.Phase.COMPLETED);

        // Verify ALL notifications generated for guide 77
        var notifTypes = jdbc.queryForList("SELECT type FROM user_notification WHERE user_id=77", String.class);
        assertThat(notifTypes).contains(
                "GUIDE_ASSIGNED", "INCIDENT_RESOLVED", "DEPARTURE_UPDATED", "REPORT_REVIEWED");
        assertThat(notifTypes.stream().filter("REPORT_REVIEWED"::equals).count()).isEqualTo(2); // revision + approved

        // Verify audit trail in departure_operation_event
        var auditActions = jdbc.queryForList("SELECT action FROM departure_operation_event WHERE departure_id=100", String.class);
        assertThat(auditActions).contains(
                "GUIDE_ASSIGNMENT", "GUIDE_ACKNOWLEDGED", "ATTENDANCE_BATCH", "ATTENDANCE",
                "INCIDENT_REPORTED", "INCIDENT_RESOLVED", "REPORT_SUBMITTED", "REVISION_REQUESTED", "APPROVED");

        // Verify ReviewEligibility: customer 10 (RETURNED) = true, customer 11 (NO_SHOW) = false
        when(auth.getUserById(10L)).thenReturn(Map.of("email", "khach10@sgu.edu.vn"));
        when(auth.getUserById(11L)).thenReturn(Map.of("email", "khach11@sgu.edu.vn"));
        when(payments.getBookingPaymentEvidence(1)).thenReturn(Map.of("paidPayment", true, "paidProvider", true, "openReconciliation", false));
        when(payments.getPaymentStatus(1)).thenReturn(Map.of("status", "PAID", "totalBookingTourExpense", new BigDecimal("2000000"), "dayOfPay", "2026-11-20T10:00:00"));
        when(invoices.getInvoiceByBookingId(1)).thenReturn(Map.of("status", "PAID", "totalBookingTourExpense", new BigDecimal("2000000"), "dayOfPay", "2026-11-20T10:00:05"));

        var eligibility = new ReviewEligibilityService(jdbc, access, tours, auth, payments, invoices);
        when(access.accountId()).thenReturn(10);
        assertThat(eligibility.check(7L).eligible()).isTrue();
        when(access.accountId()).thenReturn(11);
        assertThat(eligibility.check(7L).eligible()).isFalse();
    }

    @Test
    void rbac4RoleMatrixEnforcedAcrossOperationsAndIncidents() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), VN);
        var notif = new UserNotificationService(jdbc, access, clock);
        var manifest = new DepartureManifestService(jdbc, access, tours, clock, auth, mock(AdminAuditEvents.class), invoices, txManager);
        var incidents = new DepartureIncidentService(jdbc, access, notif, json, clock, txManager);

        jdbc.update("INSERT INTO departure_guide_assignment VALUES (200, 77, 1, '2026-11-20 08:00:00', 'ACKNOWLEDGED', '2026-11-21 08:00:00', NULL)");
        when(tours.getDeparture(200)).thenReturn(Map.of(
                "departure_date", "2026-12-01T08:00:00", "return_date", "2026-12-03T18:00:00",
                "operational_status", "OPEN", "tour_code", "SGU-200"));

        // 1. SGU_SUPER_ADMIN -> allowed
        when(access.accountId()).thenReturn(1);
        when(access.admin()).thenReturn(true);
        assertThat(manifest.get(200).phase()).isEqualTo(DepartureManifestService.Phase.SCHEDULED);
        assertThat(incidents.list(200)).isEmpty();

        // 2. Điều hành viên -> allowed
        actAsDispatcher(50);
        assertThat(manifest.get(200).phase()).isEqualTo(DepartureManifestService.Phase.SCHEDULED);

        // 3. Assigned HDV (77) -> allowed
        actAsGuide(77);
        assertThat(manifest.get(200).phase()).isEqualTo(DepartureManifestService.Phase.SCHEDULED);

        // 4. Non-assigned HDV (88) -> 404 NOT_FOUND
        actAsGuide(88);
        assertThatThrownBy(() -> manifest.get(200))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThatThrownBy(() -> incidents.list(200))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        // 5. Regular customer (99) -> 403 FORBIDDEN
        when(access.accountId()).thenReturn(99);
        when(access.admin()).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(false);
        assertThatThrownBy(() -> manifest.get(200))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }
}
