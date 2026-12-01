package com.example.booking_service.reservation;

import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.operations.AdminAuditEvents;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
public class DepartureManifestService {
    public enum Attendance { EXPECTED, BOARDED, NO_SHOW, RETURNED, SEPARATED, UNVERIFIED_RETURN }
    public enum Phase { SCHEDULED, BOARDING, IN_PROGRESS, AWAITING_CLOSEOUT, COMPLETED, CANCELLED, INCIDENT, OVERDUE_UNCONFIRMED }

    public record Passenger(int customerId, int bookingId, String name, Attendance status, String note, String meetingPointName,
                            String pickupTime, int accountId, String guardianNote, BookingPickupService.PickupStatus pickupStatus) {}
    public record Manifest(Phase phase, LocalDateTime completedAt, Integer completedBy, String closeoutNote,
                           List<Passenger> passengers, Integer guideAccountId, String outcome,
                           LocalDateTime actualDepartureAt, Integer confirmedBy,
                           String guideAssignmentStatus, LocalDateTime guideRespondedAt, String guideDeclineReason,
                           boolean passengerDetailsRestricted) {
        public Manifest(Phase phase, LocalDateTime completedAt, Integer completedBy, String closeoutNote,
                        List<Passenger> passengers, Integer guideAccountId, String outcome,
                        LocalDateTime actualDepartureAt, Integer confirmedBy) {
            this(phase, completedAt, completedBy, closeoutNote, passengers, guideAccountId, outcome,
                    actualDepartureAt, confirmedBy, null, null, null, false);
        }
    }
    public record AssignedSummaryItem(int departureId, Integer tourId, String tourCode, String tourName,
                                      LocalDateTime startAt, LocalDateTime endAt, Phase phase,
                                      String assignmentStatus, LocalDateTime respondedAt,
                                      int passengerCount, String reportStatus,
                                      Map<String, Object> primaryMeetingPoint, Map<String, Object> vehicle) {}
    public record AssignedSummaryPage(List<AssignedSummaryItem> items, int page, int size, int total, boolean hasNext) {}
    public record Report(int guideId, String status, String summary, String incidentNote, String handoverNote,
                         LocalDateTime submittedAt, Integer reviewedBy, LocalDateTime reviewedAt, String adminComment) {}
    public enum Progress { NOT_STARTED, IN_PROGRESS, COMPLETED, DELAYED, SKIPPED }
    public record Checkpoint(int id, int day, String title, Progress status, LocalDateTime actualTime, String note) {}
    private record GuideAssignment(int guideId, String status, LocalDateTime respondedAt, String declineReason) {
        boolean active() { return !"DECLINED".equalsIgnoreCase(status); }
    }
    private record Closeout(LocalDateTime at, Integer actor, String note, String outcome, LocalDateTime actualDepartureAt, Integer confirmedBy) {}
    private record Schedule(LocalDateTime departure, LocalDateTime returns, String status, String code,
                            List<BookingPickupService.Option> pickups) {}

    private final JdbcTemplate jdbc;
    private final BookingAccess access;
    private final TourInternalClient tours;
    private final Clock clock;
    private final AuthInternalClient accounts;
    private final AdminAuditEvents auditEvents;
    private final InvoiceInternalClient invoices;
    private final TransactionTemplate tx;
    private final TransactionTemplate readCommittedTx;
    @Autowired(required = false)
    private UserNotificationService userNotifications;
    @Autowired(required = false)
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public void setUserNotifications(UserNotificationService userNotifications) {
        this.userNotifications = userNotifications;
    }

    public void setObjectMapper(com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Autowired
    public DepartureManifestService(JdbcTemplate jdbc, BookingAccess access, TourInternalClient tours, Clock clock,
                                    AuthInternalClient accounts, AdminAuditEvents auditEvents,
                                    InvoiceInternalClient invoices, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.access = access;
        this.tours = tours;
        this.clock = clock;
        this.accounts = accounts;
        this.auditEvents = auditEvents;
        this.invoices = invoices;
        this.tx = new TransactionTemplate(manager);
        this.readCommittedTx = new TransactionTemplate(manager);
        this.readCommittedTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Manifest get(int departureId) {
        requireOperator(departureId);
        var schedule = schedule(departureId);
        return manifest(departureId, schedule, closeout(departureId, false));
    }

    public Manifest confirmDeparture(int id, LocalDateTime actual, String reason) {
        int actor = requireOperator(id);
        var schedule = schedule(id);
        var actorProfile = auditEvents.resolveActor(actor);
        return readCommittedTx.execute(txStatus -> {
            var state = lock(id);
            if (!canOperateDepartures() && !Integer.valueOf(actor).equals(guide(id))) {
                throw canGuideOperate()
                        ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành được phân công.")
                        : new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa được phân công vận hành chuyến này.");
            }
            if (state.actualDepartureAt() != null) return manifest(id, schedule, state);
            var now = LocalDateTime.now(clock).withNano(0);
            if ((!"OPEN".equals(schedule.status()) && !"REPLACEMENT_ONLY".equals(schedule.status()))
                    || state.at() != null || now.isBefore(schedule.departure()))
                throw conflict("Chỉ xác nhận xuất phát cho chuyến đang mở đã đến giờ khởi hành.");
            boolean late = actual != null || !now.isBefore(schedule.departure().plusMinutes(15))
                    || !now.isBefore(schedule.returns());
            String explanation = reason == null ? null : reason.strip();
            if (late && (actual == null || explanation == null || explanation.isBlank()))
                throw conflict("Nhập giờ xuất phát thực tế và lý do xác nhận muộn.");
            var recorded = actual == null ? now : actual.withNano(0);
            if (recorded.isBefore(schedule.departure().minusMinutes(90)) || recorded.isAfter(now)
                    || !recorded.isBefore(schedule.returns()))
                throw conflict("Giờ xuất phát thực tế phải từ lúc mở điểm danh đến trước giờ về và không ở tương lai.");
            jdbc.update("UPDATE departure_manifest SET actual_departure_at=?,confirmed_by=? WHERE departure_id=?",
                    recorded, actor, id);
            String afterStatus = now.isBefore(schedule.returns())
                    ? Phase.IN_PROGRESS.name()
                    : Phase.AWAITING_CLOSEOUT.name();
            auditEvents.record(actorProfile, "DEPARTURE_CONFIRMED", "DEPARTURE", id, departureLabel(id, schedule),
                    "Xác nhận xuất phát", explanation, Map.of("status", "OVERDUE_UNCONFIRMED"),
                    Map.of("status", afterStatus, "actualDepartureAt", recorded.toString()));
            return manifest(id, schedule, closeout(id, false));
        });
    }

    public Manifest mark(int departureId, int customerId, Attendance status) {
        return mark(departureId, customerId, status, null);
    }

    public Manifest mark(int departureId, int customerId, Attendance status, String note) {
        int actor = requireOperator(departureId);
        var schedule = schedule(departureId);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(departureId);
            if (!canOperateDepartures() && !Integer.valueOf(actor).equals(guide(departureId))) {
                throw canGuideOperate()
                        ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành được phân công.")
                        : new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa được phân công vận hành chuyến này.");
            }
            var current = manifest(departureId, schedule, closeout);
            if (current.phase() == Phase.COMPLETED || current.phase() == Phase.CANCELLED
                    || current.phase() == Phase.INCIDENT || current.phase() == Phase.SCHEDULED) {
                throw conflict("Chuyến chưa mở điểm danh hoặc đã khóa vận hành.");
            }
            var passenger = current.passengers().stream().filter(p -> p.customerId() == customerId)
                    .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                            "Hành khách không thuộc đơn đã thanh toán của chuyến."));
            if (status == null) throw conflict("Chọn trạng thái điểm danh.");
            String detail = note == null ? null : note.strip();
            // Phase 1.0(a): Allow late check-in during OVERDUE_UNCONFIRMED when a note is supplied;
            // phase remains OVERDUE_UNCONFIRMED until explicit confirmDeparture().
            if (current.phase() == Phase.OVERDUE_UNCONFIRMED && (detail == null || detail.isBlank())) {
                throw conflict("Chuyến chưa xác nhận xuất phát (OVERDUE_UNCONFIRMED); cần ghi chú khi điểm danh muộn.");
            }
            boolean exceptional = status == Attendance.SEPARATED || status == Attendance.UNVERIFIED_RETURN;
            if (exceptional && (detail == null || detail.isBlank())) throw conflict("Cần ghi lý do và cách xử lý ngoại lệ.");
            if (status == passenger.status() && java.util.Objects.equals(detail, passenger.note())) return current;
            var report = reportRow(departureId);
            if (report != null && List.of("SUBMITTED", "APPROVED").contains(report.status()))
                throw conflict("Báo cáo đang chờ duyệt hoặc đã duyệt. Cần yêu cầu bổ sung trước khi sửa điểm danh.");
            boolean operatorOverride = canOperateDepartures();
            boolean afterDeparture = current.phase() != Phase.BOARDING;
            boolean valid = switch (status) {
                case BOARDED -> passenger.status() == Attendance.EXPECTED || operatorOverride;
                case NO_SHOW -> afterDeparture && (passenger.status() == Attendance.EXPECTED || operatorOverride);
                case RETURNED, SEPARATED, UNVERIFIED_RETURN -> afterDeparture
                        && current.phase() != Phase.OVERDUE_UNCONFIRMED
                        && (passenger.status() == Attendance.BOARDED
                        || operatorOverride && List.of(Attendance.RETURNED, Attendance.SEPARATED,
                                Attendance.UNVERIFIED_RETURN).contains(passenger.status()));
                default -> false;
            };
            if (!valid) throw conflict("Không thể cập nhật hành khách sang trạng thái đã chọn.");
            jdbc.update("""
                    INSERT INTO departure_attendance(departure_id,customer_id,status,updated_at,updated_by,note)
                    VALUES (?,?,?,?,?,?)
                    ON DUPLICATE KEY UPDATE status=VALUES(status),updated_at=VALUES(updated_at),updated_by=VALUES(updated_by),note=VALUES(note)
                    """, departureId, customerId, status.name(), LocalDateTime.now(clock), actor, detail);
            audit(departureId, actor, "ATTENDANCE", "#" + customerId + " " + passenger.status() + " → " + status
                    + (detail == null ? "" : " · " + detail));
            return manifest(departureId, schedule, closeout);
        });
    }

    public Manifest markBatch(int departureId, int bookingId, List<Integer> customerIds,
                              Attendance status, String method, String note) {
        int actor = requireOperator(departureId);
        if (customerIds == null || customerIds.isEmpty() || status == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chọn ít nhất một hành khách và trạng thái điểm danh.");
        }
        String normalizedMethod = "QR".equalsIgnoreCase(method) ? "QR" : "MANUAL";
        var schedule = schedule(departureId);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(departureId);
            if (!canOperateDepartures() && !Integer.valueOf(actor).equals(guide(departureId))) {
                throw canGuideOperate()
                        ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành được phân công.")
                        : new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa được phân công vận hành chuyến này.");
            }
            var current = manifest(departureId, schedule, closeout);
            if (current.phase() == Phase.COMPLETED || current.phase() == Phase.CANCELLED
                    || current.phase() == Phase.INCIDENT || current.phase() == Phase.SCHEDULED) {
                throw conflict("Chuyến chưa mở điểm danh hoặc đã khóa vận hành.");
            }
            String detail = note == null ? null : note.strip();
            if (current.phase() == Phase.OVERDUE_UNCONFIRMED && (detail == null || detail.isBlank())) {
                throw conflict("Chuyến chưa xác nhận xuất phát (OVERDUE_UNCONFIRMED); cần ghi chú khi điểm danh muộn.");
            }
            var report = reportRow(departureId);
            if (report != null && List.of("SUBMITTED", "APPROVED").contains(report.status())) {
                throw conflict("Báo cáo đang chờ duyệt hoặc đã duyệt.");
            }
            var byCustomer = new java.util.HashMap<Integer, Passenger>();
            for (var p : current.passengers()) {
                if (p.bookingId() == bookingId) byCustomer.put(p.customerId(), p);
            }
            LocalDateTime now = LocalDateTime.now(clock);
            for (Integer cid : customerIds.stream().distinct().toList()) {
                var p = byCustomer.get(cid);
                if (p == null) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Hành khách #" + cid + " không thuộc đơn #" + bookingId + ".");
                }
                try {
                    jdbc.update("""
                            INSERT INTO departure_attendance(departure_id,customer_id,status,updated_at,updated_by,note,method)
                            VALUES (?,?,?,?,?,?,?)
                            ON DUPLICATE KEY UPDATE status=VALUES(status),updated_at=VALUES(updated_at),
                                updated_by=VALUES(updated_by),note=VALUES(note),method=VALUES(method)
                            """, departureId, cid, status.name(), now, actor, detail, normalizedMethod);
                } catch (org.springframework.jdbc.BadSqlGrammarException legacy) {
                    jdbc.update("""
                            INSERT INTO departure_attendance(departure_id,customer_id,status,updated_at,updated_by,note)
                            VALUES (?,?,?,?,?,?)
                            ON DUPLICATE KEY UPDATE status=VALUES(status),updated_at=VALUES(updated_at),
                                updated_by=VALUES(updated_by),note=VALUES(note)
                            """, departureId, cid, status.name(), now, actor, detail);
                }
            }
            audit(departureId, actor, "ATTENDANCE_BATCH",
                    "Booking #" + bookingId + " (" + customerIds.size() + " khách) → " + status + " [" + normalizedMethod + "]");
            return manifest(departureId, schedule, closeout);
        });
    }

    public String exportCsv(int departureId) {
        var manifest = get(departureId);
        var sb = new StringBuilder("\uFEFF");
        sb.append("STT,MaDon,HanhKhach,TrangThaiDiemDanh,DiemDon,GioDon,GhiChu,NguoiGiamHo\r\n");
        int idx = 1;
        for (var p : manifest.passengers()) {
            sb.append(idx++).append(',')
                    .append(p.bookingId()).append(',')
                    .append(csvCell(p.name())).append(',')
                    .append(csvCell(p.status() == null ? "" : p.status().name())).append(',')
                    .append(csvCell(p.meetingPointName())).append(',')
                    .append(csvCell(p.pickupTime())).append(',')
                    .append(csvCell(p.note())).append(',')
                    .append(csvCell(p.guardianNote())).append("\r\n");
        }
        return sb.toString();
    }

    private static String csvCell(String raw) {
        if (raw == null) return "";
        String safe = raw;
        if (!safe.isEmpty() && ("=+-@\t\r".indexOf(safe.charAt(0)) >= 0)) {
            safe = "'" + safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    public Manifest complete(int departureId, String note) {
        return complete(departureId, note, false);
    }

    public Manifest complete(int departureId, String note, boolean override) {
        int actor = requireDepartureOperator();
        var schedule = schedule(departureId);
        var actorProfile = auditEvents.resolveActor(actor);
        return tx.execute(txStatus -> {
            var current = manifest(departureId, schedule, lock(departureId));
            if (current.phase() == Phase.COMPLETED) return current;
            if (current.phase() != Phase.AWAITING_CLOSEOUT || !terminal(current))
                throw conflict("Chỉ chốt sau giờ về và khi đã xử lý toàn bộ danh sách hành khách.");
            var report = reportRow(departureId);
            if (report == null || !"APPROVED".equals(report.status())) {
                if (!override || note == null || note.isBlank())
                    throw conflict("Cần báo cáo đã duyệt hoặc ghi rõ lý do chốt ngoại lệ.");
                audit(departureId, actor, "CLOSE_OVERRIDE", note);
            }
            String outcome = current.passengers().isEmpty() ? "COMPLETED_NO_PASSENGERS"
                    : current.passengers().stream().allMatch(p -> p.status() == Attendance.NO_SHOW) ? "COMPLETED_NO_SHOW" : "COMPLETED";
            String closeoutNote = note == null ? null : note.strip();
            var closeout = new Closeout(LocalDateTime.now(clock).withNano(0), actor, closeoutNote, outcome,
                    current.actualDepartureAt(), current.confirmedBy());
            jdbc.update("UPDATE departure_manifest SET completed_at=?,completed_by=?,closeout_note=?,outcome=? WHERE departure_id=?",
                    closeout.at(), actor, closeout.note(), outcome, departureId);
            auditEvents.record(actorProfile, override ? "DEPARTURE_FORCE_COMPLETED" : "DEPARTURE_COMPLETED",
                    "DEPARTURE", departureId, departureLabel(departureId, schedule), "Chốt hoàn thành chuyến",
                    closeout.note(), Map.of("status", current.phase()), Map.of("status", outcome));
            return manifest(departureId, schedule, closeout);
        });
    }

    @Transactional(readOnly = true)
    public List<Integer> assignedDepartures() {
        return jdbc.queryForList("""
                SELECT departure_id FROM departure_guide_assignment
                WHERE guide_account_id=? AND COALESCE(status, 'ASSIGNED') <> 'DECLINED'
                ORDER BY assigned_at DESC, departure_id DESC
                """, Integer.class, access.accountId());
    }

    public AssignedSummaryPage assignedSummary(String scope, int page, int size) {
        int actor = access.accountId();
        if (!canGuideOperate() && !canOperateDepartures()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền hướng dẫn viên để xem danh sách chuyến được phân công.");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tham số phân trang không hợp lệ.");
        }
        String normalizedScope = scope == null || scope.isBlank() ? "all" : scope.strip().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("all", "upcoming", "active", "awaiting", "completed").contains(normalizedScope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phạm vi lọc không hợp lệ.");
        }
        record Row(int departureId, String status, LocalDateTime respondedAt,
                   LocalDateTime completedAt, LocalDateTime actualDepartureAt, String reportStatus) {}
        var rows = jdbc.query("""
                SELECT a.departure_id, COALESCE(a.status, 'ASSIGNED') AS assign_status, a.responded_at,
                       m.completed_at, m.actual_departure_at, r.status AS report_status
                FROM departure_guide_assignment a
                LEFT JOIN departure_manifest m ON m.departure_id = a.departure_id
                LEFT JOIN departure_trip_report r ON r.departure_id = a.departure_id
                WHERE a.guide_account_id = ? AND COALESCE(a.status, 'ASSIGNED') <> 'DECLINED'
                ORDER BY a.assigned_at DESC, a.departure_id DESC
                """, (rs, idx) -> new Row(
                rs.getInt("departure_id"),
                rs.getString("assign_status"),
                rs.getObject("responded_at", LocalDateTime.class),
                rs.getObject("completed_at", LocalDateTime.class),
                rs.getObject("actual_departure_at", LocalDateTime.class),
                rs.getString("report_status")), actor);
        if (rows.isEmpty()) {
            return new AssignedSummaryPage(List.of(), page, size, 0, false);
        }
        var departureIds = rows.stream().map(Row::departureId).toList();
        var passengerCounts = batchPassengerCounts(departureIds);
        var catalogById = new java.util.HashMap<Integer, Map<String, Object>>();
        for (int offset = 0; offset < departureIds.size(); offset += 100) {
            var chunk = departureIds.subList(offset, Math.min(departureIds.size(), offset + 100));
            try {
                var batch = tours.getDeparturesBatch(Map.of("departureIds", chunk));
                if (batch != null) {
                    for (var item : batch) {
                        Object rawId = item.get("departureId") != null ? item.get("departureId") : item.get("id");
                        if (rawId instanceof Number num) {
                            catalogById.put(num.intValue(), item);
                        }
                    }
                }
            } catch (FeignException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được thông tin lịch khởi hành.");
            }
        }
        var filtered = new java.util.ArrayList<AssignedSummaryItem>();
        for (var row : rows) {
            var info = catalogById.get(row.departureId());
            if (info == null) continue;
            LocalDateTime start = firstDate(info, "startAt", "departureDate", "departure_date", "departure");
            LocalDateTime end = firstDate(info, "endAt", "returnDate", "return_date");
            String opStatus = firstString(info, "operationalStatus", "operational_status", "status");
            if (opStatus == null) opStatus = "OPEN";
            Phase computedPhase = (start != null && end != null)
                    ? phase(new Schedule(start, end, opStatus, firstString(info, "tourCode", "tour_code", "code"), List.of()),
                            new Closeout(row.completedAt(), null, null, null, row.actualDepartureAt(), null))
                    : (row.completedAt() != null ? Phase.COMPLETED : Phase.SCHEDULED);
            boolean matches = switch (normalizedScope) {
                case "upcoming" -> computedPhase == Phase.SCHEDULED || computedPhase == Phase.BOARDING;
                case "active" -> computedPhase == Phase.IN_PROGRESS || computedPhase == Phase.OVERDUE_UNCONFIRMED;
                case "awaiting" -> computedPhase == Phase.AWAITING_CLOSEOUT;
                case "completed" -> computedPhase == Phase.COMPLETED;
                default -> true;
            };
            if (!matches) continue;
            Integer tourId = info.get("tourId") instanceof Number n ? n.intValue() : null;
            @SuppressWarnings("unchecked")
            Map<String, Object> meetingPoint = info.get("primaryMeetingPoint") instanceof Map<?, ?> mp
                    ? (Map<String, Object>) mp : null;
            @SuppressWarnings("unchecked")
            Map<String, Object> vehicle = info.get("vehicle") instanceof Map<?, ?> v
                    ? (Map<String, Object>) v
                    : (info.get("vehicleId") != null || info.get("vehicleType") != null)
                        ? Map.of(
                            "vehicleId", info.get("vehicleId") == null ? "" : info.get("vehicleId"),
                            "vehicleType", info.get("vehicleType") == null ? "" : info.get("vehicleType"),
                            "vehicleCapacity", info.get("vehicleCapacity") == null ? 0 : info.get("vehicleCapacity"))
                        : null;
            filtered.add(new AssignedSummaryItem(
                    row.departureId(),
                    tourId,
                    firstString(info, "tourCode", "tour_code", "code"),
                    firstString(info, "tourName", "tour_title", "title"),
                    start,
                    end,
                    computedPhase,
                    row.status(),
                    row.respondedAt(),
                    passengerCounts.getOrDefault(row.departureId(), 0),
                    row.reportStatus(),
                    meetingPoint,
                    vehicle));
        }
        int startIdx = (int) Math.min((long) page * size, filtered.size());
        int endIdx = Math.min(startIdx + size, filtered.size());
        return new AssignedSummaryPage(List.copyOf(filtered.subList(startIdx, endIdx)),
                page, size, filtered.size(), endIdx < filtered.size());
    }

    public Manifest acknowledgeGuide(int departureId) {
        int actor = access.accountId();
        var schedule = schedule(departureId);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(departureId);
            var assigned = guideAssignment(departureId);
            if (assigned == null || assigned.guideId() != actor || !assigned.active()) {
                throw canGuideOperate()
                        ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy phân công hướng dẫn viên cho chuyến này.")
                        : new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ hướng dẫn viên được phân công có thể xác nhận nhận chuyến.");
            }
            if (closeout.at() != null) throw conflict("Chuyến đã chốt.");
            jdbc.update("""
                    UPDATE departure_guide_assignment SET status='ACKNOWLEDGED', responded_at=?, decline_reason=NULL
                    WHERE departure_id=? AND guide_account_id=?
                    """, LocalDateTime.now(clock).withNano(0), departureId, actor);
            audit(departureId, actor, "GUIDE_ACKNOWLEDGED", "HDV #" + actor + " đã xác nhận nhận chuyến");
            return manifest(departureId, schedule, closeout);
        });
    }

    public Manifest declineGuide(int departureId, String reason) {
        int actor = access.accountId();
        String trimmed = reason == null ? null : reason.strip();
        if (trimmed == null || trimmed.isBlank() || trimmed.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần nhập lý do từ chối phân công (tối đa 500 ký tự).");
        }
        var schedule = schedule(departureId);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(departureId);
            var assigned = guideAssignment(departureId);
            if (assigned == null || assigned.guideId() != actor || !assigned.active()) {
                throw canGuideOperate()
                        ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy phân công hướng dẫn viên cho chuyến này.")
                        : new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ hướng dẫn viên được phân công có thể từ chối chuyến.");
            }
            if (closeout.at() != null) throw conflict("Chuyến đã chốt.");
            jdbc.update("""
                    UPDATE departure_guide_assignment SET status='DECLINED', responded_at=?, decline_reason=?
                    WHERE departure_id=? AND guide_account_id=?
                    """, LocalDateTime.now(clock).withNano(0), trimmed, departureId, actor);
            audit(departureId, actor, "GUIDE_DECLINED", trimmed);
            return manifest(departureId, schedule, closeout);
        });
    }

    public Manifest assign(int departureId, Integer guideId) {
        return assign(departureId, guideId, false, null);
    }

    public Manifest assign(int departureId, Integer guideId, boolean override, String reason) {
        int admin = requireDepartureOperator();
        var schedule = schedule(departureId);
        boolean licenseExpiringWarning = false;
        String licenseExpiryStr = null;
        if (guideId != null) {
            try {
                var status = accounts.getUserStatus(guideId.longValue(),
                        schedule.departure().toString(), schedule.returns().toString());
                if (status == null) {
                    status = accounts.getUserStatus(guideId.longValue());
                }
                if (status == null || !"ACTIVE".equals(status.get("status"))) {
                    throw conflict("Tài khoản hướng dẫn viên phải đang hoạt động.");
                }
                if (!Boolean.TRUE.equals(status.get("tourGuide"))) {
                    throw conflict("Tài khoản chưa có vai trò Hướng dẫn viên.");
                }
                Object availability = status.get("availabilityStatus");
                if (availability != null && !"ACTIVE".equalsIgnoreCase(String.valueOf(availability))) {
                    throw conflict("Hướng dẫn viên hiện không sẵn sàng (trạng thái: " + availability + ").");
                }
                if (Boolean.TRUE.equals(status.get("hasUnavailabilityOverlap"))) {
                    throw conflict("GUIDE_UNAVAILABLE: Hướng dẫn viên đã đăng ký lịch bận trùng thời gian chuyến.");
                }
                if (Boolean.FALSE.equals(status.get("licenseValid"))) {
                    if (!override || reason == null || reason.isBlank()) {
                        throw conflict("GUIDE_LICENSE_EXPIRED: Thẻ hướng dẫn viên hết hạn hoặc không hợp lệ cho chuyến này.");
                    }
                }
                Object expiryObj = status.get("licenseExpiry");
                if (expiryObj != null) {
                    licenseExpiryStr = String.valueOf(expiryObj);
                    try {
                        java.time.LocalDate expiryDate = java.time.LocalDate.parse(licenseExpiryStr.substring(0, Math.min(10, licenseExpiryStr.length())));
                        if (!expiryDate.isAfter(schedule.returns().toLocalDate().plusDays(30))) {
                            licenseExpiringWarning = true;
                        }
                    } catch (RuntimeException ignored) { }
                }
            } catch (FeignException.NotFound missing) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản hướng dẫn viên.");
            } catch (FeignException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa xác minh được tài khoản.");
            }
        }
        var preloadedSchedules = new java.util.HashMap<Integer, Schedule>();
        if (guideId != null) {
            var otherIds = jdbc.queryForList("""
                    SELECT a.departure_id FROM departure_guide_assignment a JOIN departure_manifest m ON m.departure_id=a.departure_id
                    WHERE a.guide_account_id=? AND a.departure_id<>? AND m.completed_at IS NULL
                      AND COALESCE(a.status, 'ASSIGNED') <> 'DECLINED'
                    """, Integer.class, guideId, departureId);
            for (int otherId : otherIds) {
                try {
                    preloadedSchedules.put(otherId, schedule(otherId));
                } catch (ResponseStatusException error) {
                    if (!error.getStatusCode().equals(HttpStatus.NOT_FOUND)) throw error;
                }
            }
        }
        final boolean warnLicense = licenseExpiringWarning;
        final String expiryNote = licenseExpiryStr;
        var actorProfile = auditEvents.resolveActor(admin);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(departureId);
            var priorRow = guideAssignment(departureId);
            Integer previous = priorRow != null && priorRow.active() ? priorRow.guideId() : null;
            if (java.util.Objects.equals(previous, guideId)) return manifest(departureId, schedule, closeout);
            if (closeout.at() != null) throw conflict("Chuyến đã chốt.");
            // Phase 2.2: Changing or unassigning within 24h before departure requires reason
            if (previous != null && LocalDateTime.now(clock).isAfter(schedule.departure().minusHours(24))
                    && (reason == null || reason.isBlank())) {
                throw conflict("Thay đổi hoặc gỡ hướng dẫn viên trong vòng 24 giờ trước khởi hành cần nhập lý do.");
            }
            Integer overlap = null;
            if (guideId == null) {
                jdbc.update("DELETE FROM departure_guide_assignment WHERE departure_id=?", departureId);
            } else {
                if (phase(schedule, closeout) == Phase.COMPLETED || phase(schedule, closeout) == Phase.CANCELLED) {
                    throw conflict("Không thể phân công chuyến đã chốt hoặc đã hủy.");
                }
                jdbc.update("INSERT INTO departure_guide_lock(guide_id) VALUES(?) ON DUPLICATE KEY UPDATE guide_id=guide_id", guideId);
                jdbc.queryForObject("SELECT guide_id FROM departure_guide_lock WHERE guide_id=? FOR UPDATE", Integer.class, guideId);
                overlap = overlap(departureId, guideId, schedule, preloadedSchedules);
                if (overlap != null && (!override || reason == null || reason.isBlank()))
                    throw conflict("GUIDE_SCHEDULE_CONFLICT: Trùng lịch #" + overlap);
                if (overlap != null) audit(departureId, admin, "GUIDE_OVERRIDE", "Lịch #" + overlap + " · " + reason.strip());
                if (warnLicense) audit(departureId, admin, "GUIDE_LICENSE_EXPIRING_WARNING", "Thẻ HDV #" + guideId + " hết hạn " + expiryNote);
                jdbc.update("""
                        INSERT INTO departure_guide_assignment(departure_id,guide_account_id,assigned_by,assigned_at,status,responded_at,decline_reason)
                        VALUES (?,?,?,?,'ASSIGNED',NULL,NULL)
                        ON DUPLICATE KEY UPDATE guide_account_id=VALUES(guide_account_id),
                        assigned_by=VALUES(assigned_by),assigned_at=VALUES(assigned_at),
                        status='ASSIGNED',responded_at=NULL,decline_reason=NULL
                        """, departureId, guideId, admin, LocalDateTime.now(clock));
            }
            audit(departureId, admin, "GUIDE_ASSIGNMENT", "Tài khoản " + previous + " → " + guideId
                    + (reason != null && !reason.isBlank() ? " · " + reason.strip() : ""));
            String action = guideId == null ? "GUIDE_UNASSIGNED" : overlap == null ? "GUIDE_ASSIGNED" : "GUIDE_CONFLICT_OVERRIDDEN";
            auditEvents.record(actorProfile, action, "DEPARTURE", departureId, departureLabel(departureId, schedule),
                    guideId == null ? "Gỡ phân công hướng dẫn viên" : "Phân công hướng dẫn viên",
                    reason == null || reason.isBlank() ? null : reason.strip(),
                    previous == null ? Map.of() : Map.of("guideAccountId", previous),
                    guideId == null ? Map.of() : Map.of("guideAccountId", guideId));
            if (previous != null && !java.util.Objects.equals(previous, guideId)) {
                notifyGuideInTx(previous, "GUIDE_UNASSIGNED", "Đã gỡ phân công chuyến #" + departureId,
                        "Bạn đã được gỡ khỏi phân công " + departureLabel(departureId, schedule)
                                + (reason != null && !reason.isBlank() ? " (" + reason.strip() + ")" : ""),
                        departureId, "/chuyen");
                writeDomainOutbox("guide.unassigned.v1", String.valueOf(departureId), Map.of(
                        "departureId", departureId, "guideId", previous, "actorId", admin));
            }
            if (guideId != null) {
                notifyGuideInTx(guideId, "GUIDE_ASSIGNED", "Phân công mới: " + departureLabel(departureId, schedule),
                        "Bạn vừa được phân công dẫn " + departureLabel(departureId, schedule) + ". Vui lòng xác nhận nhận chuyến.",
                        departureId, "/chuyen/" + departureId);
                writeDomainOutbox("guide.assigned.v1", String.valueOf(departureId), Map.of(
                        "departureId", departureId, "guideId", guideId, "actorId", admin));
            }
            return manifest(departureId, schedule, closeout);
        });
    }

    public java.util.Map<Integer, Integer> guideConflicts(int departureId, List<Integer> ids) {
        requireDepartureOperator();
        if (ids == null || ids.size() > 30 || ids.stream().anyMatch(id -> id == null || id < 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chọn tối đa 30 hướng dẫn viên.");
        var target = schedule(departureId);
        var result = new java.util.LinkedHashMap<Integer, Integer>();
        var last = new java.util.HashMap<Integer, Schedule>();
        for (int id : ids.stream().distinct().toList()) {
            var conflict = overlap(departureId, id, target, last);
            if (conflict != null) result.put(id, conflict);
        }
        return result;
    }

    private Integer overlap(int departureId, int guideId, Schedule target, java.util.Map<Integer, Schedule> schedules) {
        var otherIds = jdbc.queryForList("""
                SELECT a.departure_id FROM departure_guide_assignment a JOIN departure_manifest m ON m.departure_id=a.departure_id
                WHERE a.guide_account_id=? AND a.departure_id<>? AND m.completed_at IS NULL
                  AND COALESCE(a.status, 'ASSIGNED') <> 'DECLINED'
                """, Integer.class, guideId, departureId);
        for (int otherId : otherIds) {
            Schedule other;
            try {
                other = schedules.computeIfAbsent(otherId, this::schedule);
            } catch (ResponseStatusException error) {
                if (error.getStatusCode().equals(HttpStatus.NOT_FOUND)) continue;
                throw error;
            }
            if (!"CANCELLED".equals(other.status()) && target.departure().isBefore(other.returns())
                    && target.returns().isAfter(other.departure())) return otherId;
        }
        return null;
    }

    public java.util.Map<Integer, String> contacts(int departureId) {
        requireOperator(departureId);
        var manifest = get(departureId);
        // Phase 1.4: Redact passenger phone numbers for guides after completed_at + 7 days
        if (manifest.passengerDetailsRestricted()) {
            return Map.of();
        }
        var ids = manifest.passengers().stream().map(Passenger::accountId).distinct().toList();
        var result = new java.util.LinkedHashMap<Integer, String>();
        for (int offset = 0; offset < ids.size(); offset += 100) {
            var batch = ids.subList(offset, Math.min(ids.size(), offset + 100)).stream().map(Integer::longValue).toList();
            try {
                for (var row : accounts.getUsersBatch(batch)) {
                    if (row.get("id") != null && row.get("phone") instanceof String phone && !phone.isBlank())
                        result.put(Integer.parseInt(row.get("id").toString()), phone);
                }
            } catch (FeignException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được số điện thoại người đặt.");
            }
        }
        return result;
    }

    public Report report(int departureId) {
        if (!canReviewTripReports()) {
            requireOperator(departureId);
        }
        return reportRow(departureId);
    }

    public Report saveReport(int id, boolean submit, String summary, String incident, String handover) {
        int actor = requireOperator(id);
        var schedule = schedule(id);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(id);
            requireAssignedGuide(id, actor);
            var current = manifest(id, schedule, closeout);
            if (current.phase() != Phase.IN_PROGRESS && current.phase() != Phase.AWAITING_CLOSEOUT)
                throw conflict("Chỉ lập báo cáo khi chuyến đang đi hoặc chờ chốt.");
            var prior = reportRow(id);
            if (prior != null && List.of("SUBMITTED", "APPROVED").contains(prior.status())) {
                if (submit && "SUBMITTED".equals(prior.status()) && prior.guideId() == actor
                        && java.util.Objects.equals(prior.summary(), summary)
                        && java.util.Objects.equals(prior.incidentNote(), incident)
                        && java.util.Objects.equals(prior.handoverNote(), handover)) return prior;
                throw conflict("Báo cáo đã nộp hoặc đã duyệt.");
            }
            if (submit && (current.phase() != Phase.AWAITING_CLOSEOUT || !terminal(current) || handover == null || handover.isBlank()))
                throw conflict("Cần qua giờ về, xử lý xong danh sách khách và ghi nội dung bàn giao trước khi nộp.");
            jdbc.update("""
                    INSERT INTO departure_trip_report(departure_id,guide_id,status,summary,incident_note,handover_note,submitted_at)
                    VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE guide_id=VALUES(guide_id),status=VALUES(status),
                    summary=VALUES(summary),incident_note=VALUES(incident_note),handover_note=VALUES(handover_note),
                    submitted_at=VALUES(submitted_at),reviewed_at=NULL,reviewed_by=NULL
                    """, id, actor, submit ? "SUBMITTED" : "DRAFT", summary, incident, handover, submit ? LocalDateTime.now(clock) : null);
            if (submit) audit(id, actor, "REPORT_SUBMITTED", null);
            return reportRow(id);
        });
    }

    public Report review(int id, boolean approve, String comment) {
        int actor = requireTripReportReviewer();
        var actorProfile = auditEvents.resolveActor(actor);
        return tx.execute(txStatus -> {
            if (lock(id).at() != null) throw conflict("Chuyến đã chốt.");
            var report = reportRow(id);
            if (report == null || !"SUBMITTED".equals(report.status())) throw conflict("Chưa có báo cáo đang chờ duyệt.");
            if (!approve && (comment == null || comment.isBlank())) throw conflict("Cần lý do yêu cầu bổ sung.");
            String status = approve ? "APPROVED" : "REVISION_REQUESTED";
            jdbc.update("""
                    UPDATE departure_trip_report SET status=?,reviewed_by=?,reviewed_at=?,admin_comment=? WHERE departure_id=?
                    """, status, actor, LocalDateTime.now(clock), comment, id);
            audit(id, actor, status, comment);
            auditEvents.record(actorProfile, "TRIP_REPORT_REVIEWED", "DEPARTURE", id, "Chuyến #" + id,
                    approve ? "Duyệt báo cáo chuyến" : "Yêu cầu bổ sung báo cáo chuyến",
                    comment, Map.of("reportStatus", report.status()), Map.of("reportStatus", status));
            notifyGuideInTx(report.guideId(), "REPORT_REVIEWED",
                    approve ? "Báo cáo chuyến #" + id + " đã được duyệt" : "Yêu cầu bổ sung báo cáo chuyến #" + id,
                    approve ? "Điều hành viên đã duyệt báo cáo chuyến #" + id + "."
                            : "Lý do yêu cầu bổ sung: " + comment,
                    id, "/chuyen/" + id + "?tab=bao-cao");
            writeDomainOutbox("guide.report.reviewed.v1", String.valueOf(id), Map.of(
                    "departureId", id, "guideId", report.guideId(), "status", status, "reviewerId", actor));
            return reportRow(id);
        });
    }

    private Report reportRow(int id) {
        return jdbc.query("SELECT * FROM departure_trip_report WHERE departure_id=?", (rs, i) ->
                new Report(rs.getInt("guide_id"),rs.getString("status"),rs.getString("summary"),
                        rs.getString("incident_note"),rs.getString("handover_note"),
                        rs.getObject("submitted_at", LocalDateTime.class),rs.getObject("reviewed_by", Integer.class),
                        rs.getObject("reviewed_at", LocalDateTime.class),rs.getString("admin_comment")), id)
                .stream().findFirst().orElse(null);
    }

    public List<Checkpoint> checkpoints(int id) {
        requireOperator(id);
        return checkpointRows(id, fetchItinerary(id));
    }

    public List<Checkpoint> progress(int id, int itineraryId, Progress status, String note) {
        int actor = requireOperator(id);
        if ((status == Progress.SKIPPED || status == Progress.DELAYED) && (note == null || note.isBlank()))
            throw conflict("Cần ghi lý do trễ hoặc bỏ chặng.");
        var schedule = schedule(id);
        var itinerary = fetchItinerary(id);
        return readCommittedTx.execute(txStatus -> {
            var closeout = lock(id);
            requireAssignedGuide(id, actor);
            var phase = phase(schedule, closeout);
            var report = reportRow(id);
            if ((phase != Phase.IN_PROGRESS && phase != Phase.AWAITING_CLOSEOUT)
                    || report != null && List.of("SUBMITTED", "APPROVED").contains(report.status()))
                throw conflict("Chuyến chưa chạy hoặc dữ liệu tiến độ đã khóa.");
            if (checkpointRows(id, itinerary).stream().noneMatch(row -> row.id() == itineraryId))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chặng không thuộc lịch trình chuyến.");
            var now = LocalDateTime.now(clock);
            jdbc.update("""
                    INSERT INTO departure_itinerary_progress(departure_id,itinerary_id,status,actual_time,note,updated_by,updated_at)
                    VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE status=VALUES(status),actual_time=VALUES(actual_time),
                    note=VALUES(note),updated_by=VALUES(updated_by),updated_at=VALUES(updated_at)
                    """, id, itineraryId, status.name(), now, note, actor, now);
            audit(id, actor, "ITINERARY_PROGRESS", "#" + itineraryId + " " + status + (note == null ? "" : " · " + note));
            return checkpointRows(id, itinerary);
        });
    }

    private List<Map<String, Object>> fetchItinerary(int id) {
        try {
            return tours.getItinerary(id);
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được lịch trình chuyến.");
        }
    }

    private List<Checkpoint> checkpointRows(int id, List<Map<String, Object>> itinerary) {
        var saved = new java.util.HashMap<Integer, Checkpoint>();
        jdbc.query("SELECT * FROM departure_itinerary_progress WHERE departure_id=?", rs -> {
            int key = rs.getInt("itinerary_id");
            saved.put(key, new Checkpoint(key, 0, "", Progress.valueOf(rs.getString("status")),
                    rs.getObject("actual_time", LocalDateTime.class), rs.getString("note")));
        }, id);
        return itinerary.stream().map(row -> {
            int key = ((Number) row.get("id")).intValue();
            var change = saved.get(key);
            return new Checkpoint(key, ((Number) row.get("day")).intValue(), String.valueOf(row.get("title")),
                    change == null ? Progress.NOT_STARTED : change.status(), change == null ? null : change.actualTime(),
                    change == null ? null : change.note());
        }).toList();
    }

    private void requireAssignedGuide(int id, int actor) {
        if (!Integer.valueOf(actor).equals(guide(id)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ hướng dẫn viên được phân công có thể cập nhật.");
    }

    private boolean terminal(Manifest manifest) {
        return manifest.passengers().stream().noneMatch(p -> p.status() == Attendance.EXPECTED || p.status() == Attendance.BOARDED);
    }

    private void notifyGuideInTx(int guideId, String type, String title, String body, int departureId, String actionUrl) {
        if (userNotifications == null) return;
        try {
            userNotifications.notifyUser(guideId, type, title, body, "DEPARTURE", departureId, actionUrl);
        } catch (org.springframework.dao.DataAccessException ignored) {
            // Non-fatal in minimal test schemas without user_notification
        }
    }

    private void writeDomainOutbox(String eventType, String aggregateId, Map<String, Object> payload) {
        try {
            String jsonStr = (objectMapper != null ? objectMapper : new com.fasterxml.jackson.databind.ObjectMapper())
                    .writeValueAsString(payload);
            jdbc.update("""
                    INSERT INTO booking_outbox(event_id, event_type, aggregate_type, aggregate_id,
                        aggregate_version, payload, status, attempts, available_at, created_at)
                    VALUES (?, ?, 'Departure', ?, 1, ?, 'PENDING', 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                    """, java.util.UUID.randomUUID().toString(), eventType, aggregateId, jsonStr);
        } catch (Exception ignored) {
            // Non-fatal in minimal test schemas without booking_outbox
        }
    }

    private void audit(int departureId, int actor, String action, String note) {
        jdbc.update("INSERT INTO departure_operation_event(departure_id,actor_id,action,note,created_at) VALUES(?,?,?,?,?)",
                departureId, actor, action, note, LocalDateTime.now(clock));
    }

    private GuideAssignment guideAssignment(int departureId) {
        try {
            return jdbc.query("""
                    SELECT guide_account_id, COALESCE(status, 'ASSIGNED') AS status, responded_at, decline_reason
                    FROM departure_guide_assignment WHERE departure_id=?
                    """, (rs, i) -> new GuideAssignment(
                    rs.getInt("guide_account_id"),
                    rs.getString("status"),
                    rs.getObject("responded_at", LocalDateTime.class),
                    rs.getString("decline_reason")), departureId).stream().findFirst().orElse(null);
        } catch (org.springframework.jdbc.BadSqlGrammarException legacySchema) {
            return jdbc.query("SELECT guide_account_id FROM departure_guide_assignment WHERE departure_id=?",
                    (rs, i) -> new GuideAssignment(rs.getInt("guide_account_id"), "ASSIGNED", null, null),
                    departureId).stream().findFirst().orElse(null);
        }
    }

    private Integer guide(int departureId) {
        var assignment = guideAssignment(departureId);
        return assignment != null && assignment.active() ? assignment.guideId() : null;
    }

    private boolean canOperateDepartures() {
        return access.admin() || access.can("DEPARTURES_OPERATE");
    }

    private boolean canReviewTripReports() {
        return access.admin() || access.can("TRIP_REPORTS_REVIEW");
    }

    private boolean canGuideOperate() {
        return access.admin() || access.can("TOUR_GUIDE_OPERATE");
    }

    private int requireOperator(int departureId) {
        int actor = access.accountId();
        if (canOperateDepartures() || Integer.valueOf(actor).equals(guide(departureId))) {
            return actor;
        }
        if (canGuideOperate()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành được phân công.");
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa được phân công vận hành chuyến này.");
    }

    private int requireDepartureOperator() {
        int actor = access.accountId();
        if (!canOperateDepartures()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền điều hành lịch khởi hành (DEPARTURES_OPERATE).");
        }
        return actor;
    }

    private int requireTripReportReviewer() {
        int actor = access.accountId();
        if (!canReviewTripReports()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền duyệt báo cáo chuyến (TRIP_REPORTS_REVIEW).");
        }
        return actor;
    }

    private Map<Integer, Integer> batchPassengerCounts(List<Integer> departureIds) {
        if (departureIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(departureIds.size(), "?"));
        var counts = new java.util.HashMap<Integer, Integer>();
        jdbc.query("SELECT b.tour_departure_id, COUNT(c.id) AS cnt FROM booking b JOIN customer c ON c.booking_id=b.id "
                + "WHERE b.status='CONFIRMED' AND b.tour_departure_id IN (" + placeholders + ") GROUP BY b.tour_departure_id",
                rs -> { counts.put(rs.getInt("tour_departure_id"), rs.getInt("cnt")); },
                departureIds.toArray());
        return counts;
    }

    private static LocalDateTime firstDate(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            if (map.containsKey(key) && map.get(key) != null) {
                LocalDateTime parsed = BookingMailEvents.date(map.get(key));
                if (parsed != null) return parsed;
            }
        }
        return null;
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object v = map.get(key);
            if (v instanceof String s && !s.isBlank()) return s;
        }
        return null;
    }

    private static String departureLabel(int id, Schedule schedule) {
        return schedule.code() == null || schedule.code().isBlank() ? "Chuyến #" + id : "Chuyến " + schedule.code();
    }

    private Schedule schedule(int departureId) {
        try {
            var departure = tours.getDeparture(departureId);
            if (departure == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành.");
            var start = BookingMailEvents.date(departure.get("departure_date"));
            var end = BookingMailEvents.date(departure.get("return_date"));
            if (start == null || end == null || end.isBefore(start)) {
                throw conflict("Lịch khởi hành chưa có mốc giờ đi và về hợp lệ.");
            }
            return new Schedule(start, end, String.valueOf(departure.get("operational_status")),
                    (String) departure.get("tour_code"), BookingPickupService.parseOptions(departure));
        } catch (FeignException.NotFound missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành.");
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được lịch khởi hành.");
        }
    }

    private Closeout lock(int departureId) {
        jdbc.update("""
                INSERT INTO departure_manifest(departure_id) VALUES (?)
                ON DUPLICATE KEY UPDATE departure_id=departure_id
                """, departureId);
        return closeout(departureId, true);
    }

    private Closeout closeout(int departureId, boolean lock) {
        return jdbc.query("""
                SELECT completed_at,completed_by,closeout_note,outcome,actual_departure_at,confirmed_by FROM departure_manifest WHERE departure_id=?
                """ + (lock ? " FOR UPDATE" : ""), (rs, row) -> new Closeout(
                rs.getObject("completed_at", LocalDateTime.class),
                rs.getObject("completed_by", Integer.class), rs.getString("closeout_note"), rs.getString("outcome"),
                rs.getObject("actual_departure_at", LocalDateTime.class), rs.getObject("confirmed_by", Integer.class)), departureId)
                .stream().findFirst().orElse(new Closeout(null, null, null, null, null, null));
    }

    private Manifest manifest(int id, Schedule schedule, Closeout closeout) {
        var eligible = paidBookings(id);
        var passengers = jdbc.query("""
                SELECT c.id, b.id AS booking_id, b.account_id, c.full_name, a.status, a.note, p.address AS meeting_point,p.arrival_time,c.guardian_name,c.guardian_phone
                FROM booking b
                JOIN customer c ON c.booking_id=b.id
                LEFT JOIN departure_attendance a ON a.departure_id=b.tour_departure_id AND a.customer_id=c.id
                LEFT JOIN booking_pickup_snapshot p ON p.booking_id=b.id AND p.departure_id=b.tour_departure_id
                WHERE b.tour_departure_id=? AND b.status='CONFIRMED'
                ORDER BY b.id, c.id
                """, (rs, row) -> new Passenger(rs.getInt("id"), rs.getInt("booking_id"), rs.getString("full_name"),
                rs.getString("status") == null ? Attendance.EXPECTED : Attendance.valueOf(rs.getString("status")),
                rs.getString("note"),rs.getString("meeting_point"),rs.getString("arrival_time"),rs.getInt("account_id"),
                rs.getString("guardian_name") == null ? null : rs.getString("guardian_name") + " · " + rs.getString("guardian_phone"),
                null), id);
        var selection = new java.util.HashMap<Integer, BookingPickupService.PickupStatus>();
        var confirmed = passengers.stream().filter(passenger -> eligible.contains(passenger.bookingId())).map(passenger -> {
            var status = selection.computeIfAbsent(passenger.bookingId(),
                    bookingId -> BookingPickupService.selection(jdbc, bookingId, id, schedule.pickups()).status());
            return new Passenger(passenger.customerId(), passenger.bookingId(), passenger.name(), passenger.status(),
                    passenger.note(), status == BookingPickupService.PickupStatus.CONFIRMED ? passenger.meetingPointName() : null,
                    status == BookingPickupService.PickupStatus.CONFIRMED ? passenger.pickupTime() : null,
                    passenger.accountId(), passenger.guardianNote(), status);
        }).toList();
        var assignment = guideAssignment(id);
        boolean restricted = !canOperateDepartures()
                && closeout.at() != null
                && LocalDateTime.now(clock).isAfter(closeout.at().plusDays(7));
        List<Passenger> visiblePassengers = restricted ? List.of() : confirmed;
        return new Manifest(phase(schedule, closeout), closeout.at(), closeout.actor(), closeout.note(), visiblePassengers,
                canOperateDepartures() ? (assignment != null && assignment.active() ? assignment.guideId() : null) : null,
                closeout.outcome(), closeout.actualDepartureAt(), closeout.confirmedBy(),
                assignment == null ? null : assignment.status(),
                assignment == null ? null : assignment.respondedAt(),
                assignment == null ? null : assignment.declineReason(),
                restricted);
    }

    java.util.Set<Integer> paidBookings(int id) {
        var paid = new java.util.HashSet<Integer>();
        var legacy = jdbc.query("""
                SELECT b.id, r.status AS reservation_status, r.departure_id AS reservation_departure_id
                FROM booking b LEFT JOIN booking_reservation r ON r.booking_id=b.id
                WHERE b.tour_departure_id=? AND b.status='CONFIRMED' ORDER BY b.id
                """, (rs, row) -> {
            int booking = rs.getInt("id");
            String status = rs.getString("reservation_status");
            if ("PAID".equals(status) && id == rs.getInt("reservation_departure_id")) {
                paid.add(booking);
                return null;
            }
            return booking;
        }, id).stream().filter(java.util.Objects::nonNull).toList();
        try {
            for (int offset = 0; offset < legacy.size(); offset += 100) {
                var batch = legacy.subList(offset, Math.min(legacy.size(), offset + 100));
                var batchInvoices = invoices.getInvoicesBatch(batch);
                if (batchInvoices == null) continue;
                for (var invoice : batchInvoices) {
                    if ("PAID".equals(invoice.get("status")) && invoice.get("bookingId") instanceof Number booking
                            && batch.contains(booking.intValue())) paid.add(booking.intValue());
                }
            }
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Chưa đối chiếu được hóa đơn để lập danh sách hành khách.");
        }
        return paid;
    }

    private Phase phase(Schedule schedule, Closeout closeout) {
        return resolvePhase(schedule.departure(), schedule.returns(), schedule.status(), closeout.at(),
                closeout.actualDepartureAt(), LocalDateTime.now(clock));
    }

    static Phase resolvePhase(LocalDateTime start, LocalDateTime end, String status, LocalDateTime completedAt,
                              LocalDateTime actualDeparture, LocalDateTime now) {
        if (completedAt != null) return Phase.COMPLETED;
        if ("CANCELLED".equals(status)) return Phase.CANCELLED;
        if ("SUSPENDED".equals(status)) return Phase.INCIDENT;
        if (start == null || end == null || (!"OPEN".equals(status) && !"REPLACEMENT_ONLY".equals(status))) {
            return Phase.SCHEDULED;
        }
        if (actualDeparture != null) return now.isBefore(end) ? Phase.IN_PROGRESS : Phase.AWAITING_CLOSEOUT;
        if (!now.isBefore(start)) return Phase.OVERDUE_UNCONFIRMED;
        return now.isBefore(start.minusMinutes(90)) ? Phase.SCHEDULED : Phase.BOARDING;
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
