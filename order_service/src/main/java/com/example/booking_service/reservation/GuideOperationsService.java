package com.example.booking_service.reservation;

import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import feign.FeignException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class GuideOperationsService {
    public record ScheduleItem(int departureId, Integer guideId, Integer guideAccountId,
                               String guideCode, String guideName,
                               Integer tourId, String tourCode, String tourName,
                               LocalDateTime startAt, LocalDateTime endAt,
                               String assignmentStatus, String phase, int openIncidents) {}

    public record GuideStatsItem(int guideId, int guideAccountId, String guideCode, String guideName,
                                 int totalAssigned, int acknowledgedCount, int declinedCount,
                                 int completedCount, int incidentCount, int reportSubmittedCount) {}

    private final JdbcTemplate jdbc;
    private final BookingAccess access;
    private final TourInternalClient tours;
    private final AuthInternalClient accounts;
    private final Clock clock;

    public GuideOperationsService(JdbcTemplate jdbc, BookingAccess access,
                                  TourInternalClient tours, AuthInternalClient accounts, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.tours = tours;
        this.accounts = accounts;
        this.clock = clock;
    }

    public List<ScheduleItem> schedule(LocalDate from, LocalDate to) {
        requireOperatorOrGuideReader();
        record Row(int departureId, Integer guideId, String status, LocalDateTime completedAt, LocalDateTime actualDepartureAt) {}
        var rows = jdbc.query("""
                SELECT d.departure_id, a.guide_account_id,
                       CASE WHEN a.guide_account_id IS NOT NULL THEN COALESCE(a.status, 'ASSIGNED') END AS status,
                       m.completed_at, m.actual_departure_at
                FROM (
                    SELECT departure_id FROM departure_guide_assignment
                    UNION SELECT departure_id FROM departure_manifest
                ) d
                LEFT JOIN departure_guide_assignment a ON a.departure_id = d.departure_id
                LEFT JOIN departure_manifest m ON m.departure_id = d.departure_id
                ORDER BY d.departure_id DESC
                """, (rs, idx) -> new Row(
                rs.getInt("departure_id"),
                rs.getObject("guide_account_id", Integer.class),
                rs.getString("status"),
                rs.getObject("completed_at", LocalDateTime.class),
                rs.getObject("actual_departure_at", LocalDateTime.class)));

        var depIds = rows.stream().map(Row::departureId).distinct().toList();
        var guideIds = rows.stream().map(Row::guideId).filter(java.util.Objects::nonNull).distinct().toList();
        var depMap = depIds.isEmpty() ? Map.<Integer, Map<String, Object>>of() : fetchDeparturesBatch(depIds);
        var guideMap = guideIds.isEmpty() ? Map.<Integer, Map<String, Object>>of() : fetchGuidesBatch(guideIds);

        var openIncidents = new HashMap<Integer, Integer>();
        jdbc.query("SELECT departure_id, COUNT(*) AS cnt FROM departure_incident WHERE status IN ('OPEN', 'ACKNOWLEDGED') GROUP BY departure_id",
                rs -> { openIncidents.put(rs.getInt("departure_id"), rs.getInt("cnt")); });
        LocalDateTime now = LocalDateTime.now(clock);
        var result = new ArrayList<ScheduleItem>();
        var seenDepartures = new java.util.HashSet<Integer>();
        for (var row : rows) {
            seenDepartures.add(row.departureId());
            var dep = depMap.get(row.departureId());
            if (dep == null) continue;
            LocalDateTime start = parseDate(dep, "startAt", "departureDate", "departure_date", "departure");
            LocalDateTime end = parseDate(dep, "endAt", "returnDate", "return_date", "returns");
            if (!matchesRange(start, end, from, to)) continue;
            var guide = row.guideId() == null ? Map.<String, Object>of() : guideMap.getOrDefault(row.guideId(), Map.of());
            String opStatus = firstStr(dep, "status", "operationalStatus", "operational_status");
            String phase = DepartureManifestService.resolvePhase(start, end, opStatus, row.completedAt(), row.actualDepartureAt(), now).name();
            Integer tourId = dep.get("tourId") instanceof Number n ? n.intValue() : null;
            result.add(new ScheduleItem(
                    row.departureId(),
                    row.guideId(),
                    row.guideId(),
                    firstStr(guide, "guideCode"),
                    firstStr(guide, "fullName", "name"),
                    tourId,
                    firstStr(dep, "tourCode", "code"),
                    firstStr(dep, "tourName", "title"),
                    start,
                    end,
                    row.status(),
                    phase, openIncidents.getOrDefault(row.departureId(), 0)));
        }

        // Also include unassigned open departures in [from, to] so dispatchers can assign guides directly
        try {
            var allDeps = tours.reportDepartures();
            if (allDeps != null) {
                for (var dep : allDeps) {
                    Object rawId = dep.get("id") != null ? dep.get("id") : dep.get("departureId");
                    if (!(rawId instanceof Number n)) continue;
                    int depId = n.intValue();
                    if (seenDepartures.contains(depId)) continue;
                    String opStatus = firstStr(dep, "operationalStatus", "operational_status", "status");
                    if (!"OPEN".equals(opStatus) && !"REPLACEMENT_ONLY".equals(opStatus)) continue;
                    LocalDateTime start = parseDate(dep, "departure", "startAt", "departureDate", "departure_date");
                    LocalDateTime end = parseDate(dep, "returnDate", "endAt", "return_date", "returns");
                    if (!matchesRange(start, end, from, to)) continue;
                    Integer tourId = dep.get("tourId") instanceof Number tid ? tid.intValue() : null;
                    String phase = DepartureManifestService.resolvePhase(start, end, opStatus, null, null, now).name();
                    result.add(new ScheduleItem(
                            depId,
                            null,
                            null,
                            null,
                            null,
                            tourId,
                            firstStr(dep, "code", "tourCode"),
                            firstStr(dep, "title", "tourName"),
                            start,
                            end,
                            null,
                            phase, openIncidents.getOrDefault(depId, 0)));
                }
            }
        } catch (FeignException ignored) { }

        result.sort((a, b) -> {
            if (a.startAt() == null && b.startAt() == null) return Integer.compare(b.departureId(), a.departureId());
            if (a.startAt() == null) return 1;
            if (b.startAt() == null) return -1;
            return a.startAt().compareTo(b.startAt());
        });
        return result;
    }

    private static boolean matchesRange(LocalDateTime start, LocalDateTime end, LocalDate from, LocalDate to) {
        if (start == null) return true;
        if (from != null && end != null && end.toLocalDate().isBefore(from)) return false;
        if (from != null && end == null && start.toLocalDate().isBefore(from)) return false;
        if (to != null && start.toLocalDate().isAfter(to)) return false;
        return true;
    }

    public List<GuideStatsItem> stats(LocalDate from, LocalDate to) {
        requireOperatorOrGuideReader();
        record Row(int departureId, int guideId, String status, LocalDateTime completedAt, String reportStatus) {}
        var rows = jdbc.query("""
                SELECT a.departure_id, a.guide_account_id, COALESCE(a.status, 'ASSIGNED') AS status,
                       m.completed_at, r.status AS report_status
                FROM departure_guide_assignment a
                LEFT JOIN departure_manifest m ON m.departure_id = a.departure_id
                LEFT JOIN departure_trip_report r ON r.departure_id = a.departure_id
                """, (rs, idx) -> new Row(
                rs.getInt("departure_id"),
                rs.getInt("guide_account_id"),
                rs.getString("status"),
                rs.getObject("completed_at", LocalDateTime.class),
                rs.getString("report_status")));
        if (rows.isEmpty()) return List.of();

        var depIds = rows.stream().map(Row::departureId).distinct().toList();
        var depMap = (from != null || to != null) ? fetchDeparturesBatch(depIds) : Map.<Integer, Map<String, Object>>of();
        var incidentCounts = loadIncidentCountsByDeparture();

        var guideIds = rows.stream().map(Row::guideId).distinct().toList();
        var guideMap = fetchGuidesBatch(guideIds);

        class Acc {
            int total, ack, decl, comp, inc, rep;
        }
        var accByGuide = new HashMap<Integer, Acc>();
        for (var row : rows) {
            if (from != null || to != null) {
                var dep = depMap.get(row.departureId());
                if (dep != null) {
                    LocalDateTime start = parseDate(dep, "startAt", "departureDate", "departure_date");
                    if (start != null) {
                        if (from != null && start.toLocalDate().isBefore(from)) continue;
                        if (to != null && start.toLocalDate().isAfter(to)) continue;
                    }
                }
            }
            var acc = accByGuide.computeIfAbsent(row.guideId(), k -> new Acc());
            acc.total++;
            if ("ACKNOWLEDGED".equalsIgnoreCase(row.status())) acc.ack++;
            if ("DECLINED".equalsIgnoreCase(row.status())) acc.decl++;
            if (row.completedAt() != null && !"DECLINED".equalsIgnoreCase(row.status())) acc.comp++;
            if (row.reportStatus() != null && List.of("SUBMITTED", "APPROVED").contains(row.reportStatus())) acc.rep++;
            acc.inc += incidentCounts.getOrDefault(row.departureId(), 0);
        }

        var result = new ArrayList<GuideStatsItem>();
        for (var entry : accByGuide.entrySet()) {
            int gid = entry.getKey();
            var acc = entry.getValue();
            var g = guideMap.getOrDefault(gid, Map.of());
            result.add(new GuideStatsItem(
                    gid,
                    gid,
                    firstStr(g, "guideCode"),
                    firstStr(g, "fullName", "name"),
                    acc.total, acc.ack, acc.decl, acc.comp, acc.inc, acc.rep));
        }
        result.sort((a, b) -> Integer.compare(b.totalAssigned(), a.totalAssigned()));
        return result;
    }

    private void requireOperatorOrGuideReader() {
        if (!access.admin() && !access.can("DEPARTURES_OPERATE") && !access.can("GUIDES_READ")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền điều hành hoặc xem danh sách hướng dẫn viên.");
        }
    }

    private Map<Integer, Map<String, Object>> fetchDeparturesBatch(List<Integer> ids) {
        var map = new HashMap<Integer, Map<String, Object>>();
        for (int offset = 0; offset < ids.size(); offset += 100) {
            var chunk = ids.subList(offset, Math.min(ids.size(), offset + 100));
            try {
                var batch = tours.getDeparturesBatch(Map.of("departureIds", chunk));
                if (batch != null) {
                    for (var item : batch) {
                        Object rawId = item.get("departureId") != null ? item.get("departureId") : item.get("id");
                        if (rawId instanceof Number n) map.put(n.intValue(), item);
                    }
                }
            } catch (FeignException unavailable) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được lịch khởi hành.");
            }
        }
        return map;
    }

    private Map<Integer, Map<String, Object>> fetchGuidesBatch(List<Integer> ids) {
        var map = new HashMap<Integer, Map<String, Object>>();
        for (int offset = 0; offset < ids.size(); offset += 100) {
            var chunk = ids.subList(offset, Math.min(ids.size(), offset + 100));
            try {
                var batch = accounts.getTourGuidesBatch(Map.of("userIds", chunk));
                if (batch != null) {
                    for (var item : batch) {
                        Object rawId = item.get("userId") != null ? item.get("userId") : item.get("id");
                        if (rawId instanceof Number n) map.put(n.intValue(), item);
                    }
                }
            } catch (FeignException ignored) { }
        }
        return map;
    }

    private Map<Integer, Integer> loadIncidentCountsByDeparture() {
        var map = new HashMap<Integer, Integer>();
        try {
            jdbc.query("SELECT departure_id, COUNT(*) AS cnt FROM departure_incident GROUP BY departure_id",
                    rs -> { map.put(rs.getInt("departure_id"), rs.getInt("cnt")); });
        } catch (BadSqlGrammarException ignored) { }
        return map;
    }

    private static LocalDateTime parseDate(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            if (m.get(k) != null) {
                var d = BookingMailEvents.date(m.get(k));
                if (d != null) return d;
            }
        }
        return null;
    }

    private static String firstStr(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            if (m.get(k) instanceof String s && !s.isBlank()) return s;
        }
        return null;
    }
}
