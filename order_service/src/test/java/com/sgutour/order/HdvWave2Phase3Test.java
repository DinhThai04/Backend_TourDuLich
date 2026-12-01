package com.sgutour.order;

import com.example.booking_service.notification.ReminderPlanner;
import com.example.booking_service.operations.AdminAuditEvents;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.reservation.BookingGuideCardService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HdvWave2Phase3Test {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), VN); // 10:00 VN

    private JdbcTemplate jdbc;
    private BookingAccess access;
    private TourInternalClient tours;
    private AuthInternalClient auth;
    private InvoiceInternalClient invoices;
    private ObjectMapper json;
    private UserNotificationService notifications;
    private DepartureManifestService manifestService;
    private DepartureIncidentService incidentService;
    private DepartureReadiness readiness;
    private GuideOperationsService guideOps;
    private TicketQrService qrService;
    private BookingGuideCardService guideCardService;
    private DepartureUpdatedNotificationConsumer departureConsumer;

    @BeforeEach
    void setUp() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:hdv_w2_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);
        var txManager = new DataSourceTransactionManager(ds);
        json = new ObjectMapper();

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
        invoices = mock(InvoiceInternalClient.class);

        notifications = new UserNotificationService(jdbc, access, CLOCK);
        manifestService = new DepartureManifestService(
                jdbc, access, tours, CLOCK, auth, mock(AdminAuditEvents.class), invoices, txManager);
        manifestService.setUserNotifications(notifications);
        manifestService.setObjectMapper(json);

        incidentService = new DepartureIncidentService(jdbc, access, notifications, json, CLOCK, txManager);
        readiness = new DepartureReadiness(jdbc, access, tours, manifestService, auth, CLOCK);
        guideOps = new GuideOperationsService(jdbc, access, tours, auth, CLOCK);
        qrService = new TicketQrService(jdbc, access, manifestService, json, CLOCK, "test-qr-secret-key-32-chars-minimum");
        guideCardService = new BookingGuideCardService(jdbc, tours, auth, CLOCK);
        departureConsumer = new DepartureUpdatedNotificationConsumer(jdbc, notifications, json);
    }

    @Test
    void scheduleUsesActualDepartureAndCloseoutEvenWithoutAnAssignedGuide() {
        jdbc.update("""
                INSERT INTO departure_manifest(departure_id, actual_departure_at, completed_at)
                VALUES (975, '2026-11-19 04:16:00', '2026-11-21 04:16:00'),
                       (974, '2026-11-22 04:16:00', NULL)
                """);
        jdbc.update("""
                INSERT INTO departure_incident(id, departure_id, reported_by, severity, category, title, description,
                                               status, created_at, updated_at)
                VALUES (1, 974, 77, 'MEDIUM', 'VEHICLE', 'Incident', 'Description',
                        'ACKNOWLEDGED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                       (2, 974, 77, 'MEDIUM', 'VEHICLE', 'Resolved', 'Description',
                        'RESOLVED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """);
        when(access.admin()).thenReturn(true);
        when(tours.getDeparturesBatch(any())).thenReturn(List.of(
                Map.of("departureId", 975, "tourCode", "SGU-HDV-DEMO-COMP", "status", "OPEN",
                        "startAt", "2026-11-19T04:16:00", "endAt", "2026-11-21T04:16:00"),
                Map.of("departureId", 974, "tourCode", "SGU-HDV-DEMO-AWAIT", "status", "OPEN",
                        "startAt", "2026-11-22T04:16:00", "endAt", "2026-11-23T20:16:00")));

        assertThat(guideOps.schedule(null, null)).satisfiesExactly(
                completed -> {
                    assertThat(completed.tourCode()).isEqualTo("SGU-HDV-DEMO-COMP");
                    assertThat(completed.phase()).isEqualTo("COMPLETED");
                    assertThat(completed.guideAccountId()).isNull();
                },
                awaiting -> {
                    assertThat(awaiting.tourCode()).isEqualTo("SGU-HDV-DEMO-AWAIT");
                    assertThat(awaiting.phase()).isEqualTo("AWAITING_CLOSEOUT");
                    assertThat(awaiting.openIncidents()).isEqualTo(1);
                });
    }

    @Test
    void phase24_guideScheduleAndStats() {
        jdbc.update("INSERT INTO departure_manifest VALUES (10, '2026-11-26 18:00:00', 1, 'OK', 'COMPLETED', '2026-11-24 08:00:00', 1)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (10, 77, 1, '2026-11-20 08:00:00', 'ACKNOWLEDGED', '2026-11-21 08:00:00', NULL)");
        jdbc.update("INSERT INTO departure_trip_report VALUES (10, 77, 'APPROVED', 'Good', NULL, 'Handover', '2026-11-26 17:00:00', 1, '2026-11-26 17:30:00', NULL)");
        jdbc.update("INSERT INTO departure_incident VALUES (1, 10, 77, 'MEDIUM', 'VEHICLE', 'Tre xe', 'Ket xe 20p', 'RESOLVED', 1, '2026-11-25 10:00:00', 'Da xu ly', '2026-11-25 09:00:00', '2026-11-25 10:00:00')");

        when(access.accountId()).thenReturn(1);
        when(access.admin()).thenReturn(false);
        when(access.can("GUIDES_READ")).thenReturn(true);
        when(tours.getDeparturesBatch(any())).thenReturn(List.of(Map.of(
                "departureId", 10, "tourId", 2, "tourCode", "SGU-010", "tourName", "Da Lat",
                "startAt", "2026-11-24T08:00:00", "endAt", "2026-11-26T17:00:00", "status", "OPEN")));
        when(auth.getTourGuidesBatch(any())).thenReturn(List.of(Map.of(
                "userId", 77, "guideCode", "HDV-0001", "fullName", "Nguyen Huong Dan")));

        var schedule = guideOps.schedule(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(schedule).hasSize(1);
        assertThat(schedule.getFirst().guideCode()).isEqualTo("HDV-0001");
        assertThat(schedule.getFirst().phase()).isEqualTo("COMPLETED");

        var stats = guideOps.stats(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(stats).hasSize(1);
        assertThat(stats.getFirst().completedCount()).isEqualTo(1);
        assertThat(stats.getFirst().incidentCount()).isEqualTo(1);
        assertThat(stats.getFirst().reportSubmittedCount()).isEqualTo(1);
    }

    @Test
    void phase31_32_33_incidentsNotificationsOutboxAndGuideReminders() {
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (20, 77, 1, '2026-11-20 08:00:00', 'ASSIGNED', NULL, NULL)");
        when(access.accountId()).thenReturn(77);
        when(access.admin()).thenReturn(false);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);

        // Guide creates CRITICAL incident -> outbox event + readiness alert
        var inc = incidentService.create(20, DepartureIncidentService.Severity.CRITICAL,
                DepartureIncidentService.Category.MEDICAL, "Khach say nang", "Can ho tro y te");
        assertThat(inc.status()).isEqualTo(DepartureIncidentService.Status.OPEN);
        Integer outboxCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM booking_outbox WHERE event_type='departure.incident.reported.v1'", Integer.class);
        assertThat(outboxCount).isEqualTo(1);

        // Readiness emits INCIDENT_REPORTED for open CRITICAL incident
        when(access.accountId()).thenReturn(1);
        when(access.can("DEPARTURES_OPERATE")).thenReturn(true);
        when(tours.reportDepartures()).thenReturn(List.of(Map.of(
                "id", 20, "tourId", 1, "code", "D20", "title", "T20",
                "departure", "2026-11-29T08:00:00", "operationalStatus", "OPEN", "vehicleCapacity", 30)));
        assertThat(readiness.alerts(0, 20, null, null).items())
                .extracting(DepartureReadiness.Alert::issue)
                .contains(DepartureReadiness.Issue.INCIDENT_REPORTED);

        // Operator resolves incident -> creates user_notification for guide 77 in same tx
        var resolved = incidentService.update(20, inc.id(), DepartureIncidentService.Status.RESOLVED, "Da dua khach den tram y te");
        assertThat(resolved.status()).isEqualTo(DepartureIncidentService.Status.RESOLVED);

        // Catalog tour.departure.updated.v1 consumer notifies guide 77
        departureConsumer.handlePayload("{\"payload\":{\"departureId\":20,\"changeType\":\"VEHICLE_UPDATED\"}}");

        // Guide reminder scheduler creates GUIDE_ACK_REMINDER once (idempotent on second run)
        when(tours.getDeparturesBatch(any())).thenReturn(List.of(Map.of(
                "departureId", 20, "startAt", "2026-11-29T08:00:00"))); // 22h from now <= 48h
        var scheduler = new OrderReminderScheduler(mock(ReminderPlanner.class), 100, jdbc, tours, notifications, CLOCK);
        scheduler.dispatchGuideReminders();
        scheduler.dispatchGuideReminders();

        when(access.accountId()).thenReturn(77);
        assertThat(notifications.unreadCount().unreadCount()).isEqualTo(3); // incident resolved + vehicle updated + ack reminder
        var list = notifications.list(true, 0, 20);
        notifications.markRead(list.getFirst().id());
        assertThat(notifications.unreadCount().unreadCount()).isEqualTo(2);
        notifications.markAllRead();
        assertThat(notifications.unreadCount().unreadCount()).isZero();
    }

    @Test
    void phase34_35_56_signedQrBatchCheckinGuideCardAndCsvExport() {
        jdbc.update("INSERT INTO booking VALUES (101, 500, 'CONFIRMED', 30)");
        jdbc.update("INSERT INTO booking_reservation VALUES (101, 30, 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (1001, 101, '=SUM(A1:A2)', NULL, NULL)");
        jdbc.update("INSERT INTO customer VALUES (1002, 101, 'Tran Thi B', NULL, NULL)");
        jdbc.update("INSERT INTO departure_manifest VALUES (30, NULL, NULL, NULL, NULL, '2026-11-28 09:00:00', 1)");
        jdbc.update("INSERT INTO departure_guide_assignment VALUES (30, 77, 1, '2026-11-20 08:00:00', 'ACKNOWLEDGED', '2026-11-21 08:00:00', NULL)");

        when(tours.getDeparture(30)).thenReturn(Map.of(
                "departure_date", "2026-11-28T09:00:00",
                "return_date", "2026-11-30T18:00:00",
                "operational_status", "OPEN",
                "tour_code", "SGU-030"));
        when(auth.getTourGuidesBatch(any())).thenReturn(List.of(Map.of(
                "userId", 77, "fullName", "HDV Minh", "avatarUrl", "https://cdn/a.jpg", "publicPhone", "0909000111")));

        // Phase 3.5: Customer guide card visible <= 24h when CONFIRMED + ACKNOWLEDGED
        var guideInfo = guideCardService.resolveForBooking("CONFIRMED", 30);
        assertThat(guideInfo.guide()).isNotNull();
        assertThat(guideInfo.guide().displayName()).isEqualTo("HDV Minh");
        assertThat(guideInfo.guide().publicPhone()).isEqualTo("0909000111");

        // Phase 3.4: Customer issues signed QR token
        when(access.accountId()).thenReturn(500);
        when(access.admin()).thenReturn(false);
        var issued = qrService.issueToken(101);
        assertThat(issued.token()).startsWith("SGU1.");

        // Assigned guide resolves QR + error cases
        when(access.accountId()).thenReturn(77);
        when(access.can("TOUR_GUIDE_OPERATE")).thenReturn(true);
        var resolved = qrService.resolve(30, issued.token());
        assertThat(resolved.bookingId()).isEqualTo(101);
        assertThat(resolved.passengers()).hasSize(2);

        assertThatThrownBy(() -> qrService.resolve(30, "101"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("QR_LEGACY");
        assertThatThrownBy(() -> qrService.resolve(30, issued.token() + "tamper"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("QR_INVALID");
        String expired = qrService.sign(101, 30, CLOCK.instant().getEpochSecond() - 60);
        assertThatThrownBy(() -> qrService.resolve(30, expired))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("QR_EXPIRED");
        String wrongDep = qrService.sign(101, 999, CLOCK.instant().getEpochSecond() + 3600);
        assertThatThrownBy(() -> qrService.resolve(30, wrongDep))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("QR_WRONG_DEPARTURE");

        // Batch check-in stores method = QR
        manifestService.markBatch(30, 101, List.of(1001, 1002), DepartureManifestService.Attendance.BOARDED, "QR", null);
        String storedMethod = jdbc.queryForObject(
                "SELECT method FROM departure_attendance WHERE departure_id=30 AND customer_id=1001", String.class);
        assertThat(storedMethod).isEqualTo("QR");

        // Phase 5.6: CSV export includes UTF-8 BOM and neutralizes CSV formula injection
        String csv = manifestService.exportCsv(30);
        assertThat(csv).startsWith("\uFEFFSTT,MaDon,HanhKhach");
        assertThat(csv).contains("\"'=SUM(A1:A2)\"");
        assertThat(csv).contains("\"BOARDED\"");
    }
}
