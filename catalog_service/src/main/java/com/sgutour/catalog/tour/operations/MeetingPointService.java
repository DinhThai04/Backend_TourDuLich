package com.sgutour.catalog.tour.operations;

import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.tour.service.CatalogDepartureEventOutbox;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class MeetingPointService {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final JdbcTemplate jdbc;
    private final OperationAudit audit;
    private final CatalogAdminAuditEvents adminAudit;
    private final TransactionTemplate transactions;
    private CatalogDepartureEventOutbox departureOutbox;

    public MeetingPointService(JdbcTemplate jdbc, OperationAudit audit) {
        this(jdbc, audit, null, null);
    }

    @Autowired
    public MeetingPointService(JdbcTemplate jdbc, OperationAudit audit, CatalogAdminAuditEvents adminAudit,
                               PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.adminAudit = adminAudit;
        this.transactions = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    @Autowired(required = false)
    public void setDepartureOutbox(CatalogDepartureEventOutbox departureOutbox) {
        this.departureOutbox = departureOutbox;
    }

    private record DepartureRow(String status, String tourCode, Integer tourId, Integer capacity, Integer availableSeats) {}

    @Transactional(readOnly = true)
    public DepartureMeetingPoint get(int departureId, Integer tourId) {
        return publicRead(tourId)
                ? DepartureMeetingPoint.readPublic(jdbc, departureId, tourId)
                : DepartureMeetingPoint.read(jdbc, departureId);
    }

    @Transactional(readOnly = true)
    public List<DepartureMeetingPoint> options(int departureId, Integer tourId) {
        return publicRead(tourId)
                ? DepartureMeetingPoint.publicOptions(jdbc, departureId, tourId)
                : DepartureMeetingPoint.options(jdbc, departureId);
    }

    public DepartureMeetingPoint put(int departureId, DepartureMeetingPoint input) {
        if (input == null) throw invalid("Vui lòng nhập thông tin điểm tập trung.");
        var point = normalize(input);
        if (point != null && point.arrivalTime() == null) {
            throw invalid("Vui lòng nhập địa chỉ và giờ có mặt cho điểm tập trung.");
        }
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return inTx(() -> {
            var dep = lock(departureId);
            var before = DepartureMeetingPoint.options(jdbc, departureId);
            var after = new ArrayList<>(before);
            if (!after.isEmpty()) after.removeFirst();
            if (point != null) {
                String normalizedAddress = point.address().toLowerCase(Locale.ROOT);
                if (after.stream().anyMatch(existing -> existing.address() != null
                        && existing.address().toLowerCase(Locale.ROOT).equals(normalizedAddress)
                        && Objects.equals(existing.arrivalTime(), point.arrivalTime()))) {
                    throw invalid("Điểm tập trung bị trùng địa chỉ và giờ có mặt.");
                }
                after.addFirst(point);
            }
            if ("OPEN".equals(dep.status()) && after.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Lịch khởi hành đang mở bán phải có ít nhất một điểm tập trung.");
            }
            var saved = save(departureId, dep, actor, before, after);
            return saved.isEmpty() ? null : saved.getFirst();
        });
    }

    public List<DepartureMeetingPoint> replace(int departureId, List<DepartureMeetingPoint> input) {
        if (input == null || input.size() > 3) throw invalid("Mỗi chuyến nhận tối đa ba điểm tập trung.");
        var points = new ArrayList<DepartureMeetingPoint>();
        for (var point : input) {
            if (point == null) throw invalid("Vui lòng nhập địa chỉ cho mọi điểm tập trung.");
            var normalized = normalize(point);
            if (normalized == null || normalized.arrivalTime() == null) {
                throw invalid("Vui lòng nhập địa chỉ và giờ có mặt cho mọi điểm tập trung.");
            }
            if (points.stream().anyMatch(saved -> saved.address().equalsIgnoreCase(normalized.address())
                    && saved.arrivalTime().equals(normalized.arrivalTime()))) {
                throw invalid("Điểm tập trung bị trùng địa chỉ và giờ có mặt.");
            }
            points.add(normalized);
        }
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return inTx(() -> {
            var dep = lock(departureId);
            if ("OPEN".equals(dep.status()) && points.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Lịch khởi hành đang mở bán phải có ít nhất một điểm tập trung.");
            }
            return save(departureId, dep, actor, DepartureMeetingPoint.options(jdbc, departureId), points);
        });
    }

    @Transactional(readOnly = true)
    public void requireValidPickup(int departureId) {
        DepartureMeetingPoint.requireValidPickup(jdbc, departureId);
    }

    private <T> T inTx(Supplier<T> action) {
        return transactions == null ? action.get() : transactions.execute(status -> action.get());
    }

    private DepartureRow lock(int departureId) {
        var rows = jdbc.queryForList(
                "SELECT id, operational_status, tour_code, tour_id, capacity, available_seats FROM tour_departure WHERE id=? FOR UPDATE",
                departureId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành");
        }
        var row = rows.getFirst();
        Object status = row.get("operational_status");
        Object code = row.get("tour_code");
        Integer tourId = row.get("tour_id") instanceof Number n ? n.intValue() : null;
        Integer capacity = row.get("capacity") instanceof Number n ? n.intValue() : null;
        Integer available = row.get("available_seats") instanceof Number n ? n.intValue() : null;
        return new DepartureRow(status == null ? null : status.toString(),
                code == null ? null : code.toString(), tourId, capacity, available);
    }

    private boolean publicRead(Integer tourId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return tourId != null || auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken;
    }

    private DepartureMeetingPoint normalize(DepartureMeetingPoint input) {
        String address = text(input.address(), 300);
        String landmark = text(input.landmark(), 300);
        String url = text(input.directionsUrl(), 1000);
        if (url != null && !safeDirections(url)) throw invalid("Liên kết chỉ đường phải dùng HTTPS");
        if (address == null && (landmark != null || url != null || input.arrivalTime() != null)) {
            throw invalid("Nhập địa chỉ điểm tập trung trước");
        }
        return address == null ? null : new DepartureMeetingPoint(address, landmark, input.arrivalTime(), url);
    }

    private List<DepartureMeetingPoint> save(int id, DepartureRow dep, CatalogAdminAuditEvents.Actor actor,
                                             List<DepartureMeetingPoint> before, List<DepartureMeetingPoint> requested) {
        var after = requested.stream().map(point -> before.stream()
                .filter(old -> old.withRevision(null).equals(point.withRevision(null)))
                .findFirst()
                .orElseGet(() -> point.withRevision(UUID.randomUUID().toString()))).toList();
        if (Objects.equals(before, after)) return before;
        jdbc.update("DELETE FROM departure_extra_meeting_point WHERE departure_id=?", id);
        jdbc.update("DELETE FROM departure_meeting_point WHERE departure_id=?", id);
        for (int index = 0; index < after.size(); index++) {
            var point = after.get(index);
            String time = point.arrivalTime() == null ? null : CLOCK.format(point.arrivalTime());
            if (index == 0) {
                jdbc.update("""
                        INSERT INTO departure_meeting_point(departure_id,address,landmark,arrival_time,directions_url,revision_key,updated_at)
                        VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP(6))
                        """, id, point.address(), point.landmark(), time, point.directionsUrl(), point.revisionKey());
            } else {
                jdbc.update("""
                        INSERT INTO departure_extra_meeting_point(departure_id,stop_order,address,landmark,arrival_time,directions_url,revision_key)
                        VALUES (?,?,?,?,?,?,?)
                        """, id, index + 1, point.address(), point.landmark(), time, point.directionsUrl(), point.revisionKey());
            }
        }
        if (audit != null) audit.record("MEETING_POINT", id, before.toString(), after.toString());
        if (adminAudit != null) {
            boolean deleted = after.isEmpty()
                    || (after.size() < before.size() && after.stream().allMatch(before::contains));
            String actionCode = deleted ? "MEETING_POINT_DELETED" : "MEETING_POINTS_UPDATED";
            String label = dep.tourCode() == null || dep.tourCode().isBlank() ? "Chuyến #" + id : "Chuyến " + dep.tourCode();
            String summary = deleted ? "Xóa điểm tập trung" : "Cập nhật điểm tập trung";
            adminAudit.record(actor, actionCode, "OPERATIONS", "DEPARTURE", id, label, summary, null,
                    Map.of("meetingPoints", before.stream().map(MeetingPointService::auditPoint).toList()),
                    Map.of("meetingPoints", after.stream().map(MeetingPointService::auditPoint).toList()));
        }
        if (departureOutbox != null) {
            departureOutbox.enqueueMeetingPointsUpdated(id, dep.tourId(), dep.tourCode(), dep.status(),
                    dep.capacity(), dep.availableSeats(), after);
        }
        return after;
    }

    private static Map<String, Object> auditPoint(DepartureMeetingPoint point) {
        var map = new LinkedHashMap<String, Object>();
        map.put("address", point.address());
        map.put("landmark", point.landmark());
        map.put("arrivalTime", point.arrivalTime() == null ? null : CLOCK.format(point.arrivalTime()));
        map.put("directionsUrl", point.directionsUrl());
        return map;
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private String text(String value, int maxLength) {
        if (value == null || value.isBlank()) return null;
        String result = value.strip();
        if (result.codePointCount(0, result.length()) > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thông tin điểm tập trung quá dài");
        }
        return result;
    }

    private boolean safeDirections(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
