package com.example.booking_service.reservation;

import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class DepartureReadiness {
    public enum Issue {
        OVERDUE_UNCONFIRMED,
        MISSING_GUIDE,
        MISSING_VEHICLE,
        OVER_CAPACITY,
        MISSING_PICKUP,
        NEEDS_RECONFIRMATION,
        GUIDE_DECLINED,
        GUIDE_UNACKNOWLEDGED,
        GUIDE_LICENSE_EXPIRING,
        INCIDENT_REPORTED,
        REPORT_PENDING_REVIEW,
        REPORT_OVERDUE
    }

    public record Alert(int departureId, int tourId, String code, String title, LocalDateTime departure,
                        Issue issue, Integer bookingId, Integer passengers, Integer vehicleCapacity) {}
    public record Page(List<Alert> items, int total, boolean hasNext) {}

    private record GuideRow(int departureId, int guideAccountId, String status) {}
    private record ReportRow(int departureId, String status, String incidentNote) {}

    private final JdbcTemplate jdbc;
    private final BookingAccess access;
    private final TourInternalClient tours;
    private final DepartureManifestService manifests;
    private final AuthInternalClient accounts;
    private final Clock clock;

    @Autowired
    public DepartureReadiness(JdbcTemplate jdbc, BookingAccess access, TourInternalClient tours,
            DepartureManifestService manifests, AuthInternalClient accounts, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.tours = tours;
        this.manifests = manifests;
        this.accounts = accounts;
        this.clock = clock;
    }

    public DepartureReadiness(JdbcTemplate jdbc, BookingAccess access, TourInternalClient tours,
            DepartureManifestService manifests, Clock clock) {
        this(jdbc, access, tours, manifests, null, clock);
    }

    public Page alerts(int page, int size, Integer bookingId, LocalDate day) {
        if (!access.admin() && !access.can("DEPARTURES_OPERATE") && !access.can("TRIP_REPORTS_REVIEW"))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền điều hành hoặc duyệt báo cáo để xem cảnh báo vận hành.");
        if (page < 0 || size < 1 || size > 100 || bookingId != null && bookingId < 1)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bộ lọc cảnh báo không hợp lệ.");
        try {
            return scan(page, size, bookingId, day);
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa đối chiếu được lịch vận hành.", unavailable);
        }
    }

    private Page scan(int page, int size, Integer bookingId, LocalDate day) {
        var now = LocalDateTime.now(clock);
        var departures = tours.reportDepartures();
        var started = new java.util.HashSet<>(jdbc.queryForList("""
                SELECT departure_id FROM departure_manifest
                WHERE actual_departure_at IS NOT NULL
                """, Integer.class));
        var closed = new java.util.HashSet<>(jdbc.queryForList("""
                SELECT departure_id FROM departure_manifest WHERE completed_at IS NOT NULL
                """, Integer.class));
        var guideAssignments = loadGuideAssignments();
        var reports = loadReports();
        var highSeverityIncidents = loadOpenHighIncidents();
        var guideProfiles = loadGuideProfiles(guideAssignments);

        var orders = new HashMap<Integer, List<Integer>>();
        jdbc.query("""
                SELECT tour_departure_id,id FROM booking WHERE status='CONFIRMED' ORDER BY id
                """, rs -> {
            orders.computeIfAbsent(rs.getInt(1), ignored -> new ArrayList<>()).add(rs.getInt(2));
        });
        var alerts = new ArrayList<Alert>();
        for (var row : departures) {
            Object opStatus = row.get("operationalStatus");
            if (!"OPEN".equals(opStatus) && !"REPLACEMENT_ONLY".equals(opStatus)) continue;
            var departure = BookingMailEvents.date(row.get("departure"));
            var returns = BookingMailEvents.date(row.get("returnDate") != null ? row.get("returnDate") : row.get("returns"));
            int id = ((Number) row.get("id")).intValue();
            if (departure == null || closed.contains(id) || departure.isAfter(now.plusDays(7))
                    || day != null && !day.equals(departure.toLocalDate())) continue;
            var candidates = orders.getOrDefault(id, List.of());
            if (bookingId != null && !candidates.contains(bookingId)) continue;
            var paid = candidates.isEmpty() ? java.util.Set.<Integer>of() : manifests.paidBookings(id);
            boolean overdue = !now.isBefore(departure);
            boolean alreadyDeparted = started.contains(id);

            if (bookingId == null) {
                var report = reports.get(id);
                boolean hasReportIncident = report != null && report.incidentNote() != null && !report.incidentNote().isBlank();
                if (hasReportIncident || highSeverityIncidents.contains(id)) {
                    alerts.add(alert(row, departure, Issue.INCIDENT_REPORTED, null, null, null));
                }
                if (report != null && "SUBMITTED".equals(report.status())) {
                    alerts.add(alert(row, departure, Issue.REPORT_PENDING_REVIEW, null, null, null));
                }
                if (alreadyDeparted && returns != null && now.isAfter(returns.plusHours(6))
                        && (report == null || (!"SUBMITTED".equals(report.status()) && !"APPROVED".equals(report.status())))) {
                    alerts.add(alert(row, departure, Issue.REPORT_OVERDUE, null, null, null));
                }
            }

            if (alreadyDeparted && paid.isEmpty()) continue;

            if (bookingId == null && !alreadyDeparted) {
                if (overdue) alerts.add(alert(row, departure, Issue.OVERDUE_UNCONFIRMED, null, null, null));

                var guideRow = guideAssignments.get(id);
                if (guideRow == null) {
                    alerts.add(alert(row, departure, Issue.MISSING_GUIDE, null, null, null));
                } else if ("DECLINED".equalsIgnoreCase(guideRow.status())) {
                    alerts.add(alert(row, departure, Issue.GUIDE_DECLINED, null, null, null));
                    alerts.add(alert(row, departure, Issue.MISSING_GUIDE, null, null, null));
                } else {
                    if ("ASSIGNED".equalsIgnoreCase(guideRow.status()) && !departure.isAfter(now.plusHours(48))) {
                        alerts.add(alert(row, departure, Issue.GUIDE_UNACKNOWLEDGED, null, null, null));
                    }
                    if (!guideProfiles.isEmpty()) {
                        var profile = guideProfiles.get(guideRow.guideAccountId());
                        if (profile == null || (profile.get("availabilityStatus") != null
                                && !"ACTIVE".equalsIgnoreCase(String.valueOf(profile.get("availabilityStatus"))))) {
                            alerts.add(alert(row, departure, Issue.MISSING_GUIDE, null, null, null));
                        } else if (profile.get("licenseExpiry") != null) {
                            try {
                                String rawExpiry = String.valueOf(profile.get("licenseExpiry"));
                                LocalDate expiry = LocalDate.parse(rawExpiry.substring(0, Math.min(10, rawExpiry.length())));
                                LocalDate refEnd = returns != null ? returns.toLocalDate() : departure.toLocalDate();
                                if (!expiry.isAfter(refEnd.plusDays(30))) {
                                    alerts.add(alert(row, departure, Issue.GUIDE_LICENSE_EXPIRING, null, null, null));
                                }
                            } catch (RuntimeException ignored) { }
                        }
                    }
                }

                int capacity = row.get("vehicleCapacity") instanceof Number cap ? cap.intValue() : 0;
                if (capacity <= 0) alerts.add(alert(row, departure, Issue.MISSING_VEHICLE, null, null, null));
                else if (!paid.isEmpty()) {
                    int people = jdbc.query("""
                            SELECT c.booking_id FROM customer c JOIN booking b ON b.id=c.booking_id
                            WHERE b.tour_departure_id=? AND b.status='CONFIRMED'
                            """, (rs, index) -> rs.getInt(1), id).stream().filter(paid::contains).toList().size();
                    if (people > capacity) alerts.add(alert(row, departure, Issue.OVER_CAPACITY, null, people, capacity));
                }
            }
            if (!paid.isEmpty()) {
                var options = row.containsKey("meeting_points")
                        ? BookingPickupService.parseOptions(row)
                        : BookingPickupService.parseOptions(tours.getDeparture(id));
                for (int paidId : candidates) {
                    if (!paid.contains(paidId) || bookingId != null && bookingId != paidId) continue;
                    var selection = BookingPickupService.selection(jdbc, paidId, id, options);
                    switch (selection.status()) {
                        case MISSING -> {
                            if (!alreadyDeparted) alerts.add(alert(row, departure, Issue.MISSING_PICKUP, paidId, null, null));
                        }
                        case NEEDS_RECONFIRMATION -> alerts.add(alert(row, departure, Issue.NEEDS_RECONFIRMATION, paidId, null, null));
                        case CONFIRMED -> { }
                    }
                }
            }
        }
        alerts.sort(Comparator.comparing((Alert alert) -> alert.departure().isBefore(now.minusDays(7)))
                .thenComparingLong(alert -> Math.abs(java.time.Duration.between(now, alert.departure()).toSeconds()))
                .thenComparing(Alert::departureId)
                .thenComparing(Alert::issue).thenComparing(Alert::bookingId, Comparator.nullsFirst(Comparator.naturalOrder())));
        int start = (int) Math.min((long) page * size, alerts.size());
        int end = Math.min(start + size, alerts.size());
        return new Page(List.copyOf(alerts.subList(start, end)), alerts.size(), end < alerts.size());
    }

    private Map<Integer, GuideRow> loadGuideAssignments() {
        var map = new HashMap<Integer, GuideRow>();
        try {
            jdbc.query("SELECT departure_id, guide_account_id, COALESCE(status, 'ASSIGNED') AS status FROM departure_guide_assignment",
                    rs -> {
                        int depId = rs.getInt("departure_id");
                        map.put(depId, new GuideRow(depId, rs.getInt("guide_account_id"), rs.getString("status")));
                    });
        } catch (BadSqlGrammarException legacySchema) {
            jdbc.query("SELECT departure_id, guide_account_id FROM departure_guide_assignment", rs -> {
                int depId = rs.getInt("departure_id");
                map.put(depId, new GuideRow(depId, rs.getInt("guide_account_id"), "ASSIGNED"));
            });
        }
        return map;
    }

    private java.util.Set<Integer> loadOpenHighIncidents() {
        try {
            return new java.util.HashSet<>(jdbc.queryForList("""
                    SELECT DISTINCT departure_id FROM departure_incident
                    WHERE status <> 'RESOLVED' AND severity IN ('HIGH', 'CRITICAL')
                    """, Integer.class));
        } catch (BadSqlGrammarException ignored) {
            return java.util.Set.of();
        }
    }

    private Map<Integer, ReportRow> loadReports() {
        var map = new HashMap<Integer, ReportRow>();
        try {
            jdbc.query("SELECT departure_id, status, incident_note FROM departure_trip_report", rs -> {
                int depId = rs.getInt("departure_id");
                map.put(depId, new ReportRow(depId, rs.getString("status"), rs.getString("incident_note")));
            });
        } catch (BadSqlGrammarException ignored) {
            // Minimal test schemas without departure_trip_report
        }
        return map;
    }

    private Map<Integer, Map<String, Object>> loadGuideProfiles(Map<Integer, GuideRow> assignments) {
        if (accounts == null || assignments.isEmpty()) return Map.of();
        var ids = assignments.values().stream()
                .filter(g -> !"DECLINED".equalsIgnoreCase(g.status()))
                .map(GuideRow::guideAccountId)
                .distinct()
                .toList();
        if (ids.isEmpty()) return Map.of();
        var result = new HashMap<Integer, Map<String, Object>>();
        for (int offset = 0; offset < ids.size(); offset += 100) {
            var chunk = ids.subList(offset, Math.min(ids.size(), offset + 100));
            try {
                var batch = accounts.getTourGuidesBatch(Map.of("userIds", chunk));
                if (batch != null) {
                    for (var item : batch) {
                        Object rawId = item.get("userId") != null ? item.get("userId") : item.get("id");
                        if (rawId instanceof Number n) {
                            result.put(n.intValue(), item);
                        }
                    }
                }
            } catch (FeignException ignored) {
                // Non-fatal: do not break readiness dashboard if auth guide batch is transiently unavailable
            }
        }
        return result;
    }

    private static Alert alert(java.util.Map<String, Object> row, LocalDateTime departure, Issue issue, Integer booking,
            Integer people, Integer capacity) {
        return new Alert(((Number) row.get("id")).intValue(), ((Number) row.get("tourId")).intValue(),
                (String) row.get("code"), (String) row.get("title"), departure, issue, booking, people, capacity);
    }
}
