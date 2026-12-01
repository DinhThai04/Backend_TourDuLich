package com.sgutour.catalog.tour.operations;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public record DepartureMeetingPoint(
        String address, String landmark,
        LocalTime arrivalTime, String directionsUrl,
        @JsonProperty(access = JsonProperty.Access.READ_ONLY) String revisionKey) {

    public DepartureMeetingPoint(String address, String landmark, LocalTime arrivalTime, String directionsUrl) {
        this(address, landmark, arrivalTime, directionsUrl, null);
    }

    DepartureMeetingPoint withRevision(String revision) {
        return new DepartureMeetingPoint(address, landmark, arrivalTime, directionsUrl, revision);
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    @JsonProperty(value = "confirmationKey", access = JsonProperty.Access.READ_ONLY)
    public String confirmationKey() {
        String value = Stream.of(address, landmark, arrivalTime == null ? null : CLOCK.format(arrivalTime), directionsUrl)
                .map(field -> field == null ? "-1:" : field.length() + ":" + field)
                .collect(Collectors.joining());
        if (revisionKey != null) value += ":" + revisionKey;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static DepartureMeetingPoint read(JdbcTemplate jdbc, int departureId) {
        return query(jdbc, """
                SELECT address,landmark,arrival_time,directions_url,revision_key FROM departure_meeting_point WHERE departure_id=?
                """, departureId).stream().findFirst().orElse(null);
    }

    public static List<DepartureMeetingPoint> options(JdbcTemplate jdbc, int departureId) {
        return query(jdbc, """
                SELECT address,landmark,arrival_time,directions_url,revision_key FROM (
                  SELECT address,landmark,arrival_time,directions_url,revision_key,1 AS stop_order
                    FROM departure_meeting_point WHERE departure_id=?
                  UNION ALL
                  SELECT address,landmark,CAST(arrival_time AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_unicode_ci,directions_url,revision_key,stop_order
                    FROM departure_extra_meeting_point WHERE departure_id=?
                ) stops ORDER BY stop_order
                """, departureId, departureId);
    }

    public static Map<Integer, List<DepartureMeetingPoint>> allOptionsByDeparture(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<Integer, List<DepartureMeetingPoint>>();
        jdbc.query("""
                SELECT departure_id,address,landmark,arrival_time,directions_url,revision_key FROM (
                  SELECT departure_id,address,landmark,arrival_time,directions_url,revision_key,1 AS stop_order
                    FROM departure_meeting_point
                  UNION ALL
                  SELECT departure_id,address,landmark,CAST(arrival_time AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_unicode_ci,directions_url,revision_key,stop_order
                    FROM departure_extra_meeting_point
                ) stops ORDER BY departure_id, stop_order
                """, rs -> {
            int departureId = rs.getInt("departure_id");
            result.computeIfAbsent(departureId, ignored -> new ArrayList<>())
                    .add(new DepartureMeetingPoint(rs.getString("address"), rs.getString("landmark"),
                            readTime(rs.getString("arrival_time")), rs.getString("directions_url"),
                            rs.getString("revision_key")));
        });
        return result;
    }

    public static Map<Integer, List<DepartureMeetingPoint>> optionsByDepartureIds(JdbcTemplate jdbc, List<Integer> departureIds) {
        var result = new LinkedHashMap<Integer, List<DepartureMeetingPoint>>();
        if (departureIds == null || departureIds.isEmpty()) {
            return result;
        }
        String placeholders = departureIds.stream().map(ignored -> "?").collect(Collectors.joining(","));
        Object[] args = departureIds.toArray();
        jdbc.query("SELECT departure_id,address,landmark,arrival_time,directions_url,revision_key " +
                "FROM departure_meeting_point WHERE departure_id IN (" + placeholders + ")", rs -> {
            int departureId = rs.getInt("departure_id");
            result.computeIfAbsent(departureId, ignored -> new ArrayList<>())
                    .add(new DepartureMeetingPoint(rs.getString("address"), rs.getString("landmark"),
                            readTime(rs.getString("arrival_time")), rs.getString("directions_url"),
                            rs.getString("revision_key")));
        }, args);
        jdbc.query("SELECT departure_id,address,landmark,arrival_time,directions_url,revision_key " +
                "FROM departure_extra_meeting_point WHERE departure_id IN (" + placeholders + ") " +
                "ORDER BY departure_id, stop_order", rs -> {
            int departureId = rs.getInt("departure_id");
            result.computeIfAbsent(departureId, ignored -> new ArrayList<>())
                    .add(new DepartureMeetingPoint(rs.getString("address"), rs.getString("landmark"),
                            readTime(rs.getString("arrival_time")), rs.getString("directions_url"),
                            rs.getString("revision_key")));
        }, args);
        return result;
    }

    public static void requireValidPickup(JdbcTemplate jdbc, int departureId) {
        if (options(jdbc, departureId).stream().noneMatch(point ->
                point.address() != null && !point.address().isBlank() && point.arrivalTime() != null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cần ít nhất một điểm tập trung có địa chỉ và giờ có mặt trước khi mở bán.");
        }
    }

    static List<DepartureMeetingPoint> publicOptions(JdbcTemplate jdbc, int departureId, Integer tourId) {
        return query(jdbc, """
                SELECT p.address,p.landmark,p.arrival_time,p.directions_url,p.revision_key
                FROM (
                  SELECT departure_id,address,landmark,arrival_time,directions_url,revision_key,1 AS stop_order
                    FROM departure_meeting_point WHERE departure_id=?
                  UNION ALL
                  SELECT departure_id,address,landmark,CAST(arrival_time AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_unicode_ci,directions_url,revision_key,stop_order
                    FROM departure_extra_meeting_point WHERE departure_id=?
                ) p JOIN tour_departure d ON d.id=p.departure_id
                WHERE d.operational_status='OPEN' AND d.departure_date>? AND (? IS NULL OR d.tour_id=?)
                ORDER BY p.stop_order
                """, departureId, departureId, LocalDateTime.now(BUSINESS_ZONE), tourId, tourId);
    }

    static DepartureMeetingPoint readPublic(JdbcTemplate jdbc, int departureId, Integer tourId) {
        return query(jdbc, """
                SELECT p.address,p.landmark,p.arrival_time,p.directions_url,p.revision_key
                FROM departure_meeting_point p JOIN tour_departure d ON d.id=p.departure_id
                WHERE d.id=? AND d.operational_status='OPEN' AND d.departure_date>? AND (? IS NULL OR d.tour_id=?)
                """, departureId, LocalDateTime.now(BUSINESS_ZONE), tourId, tourId).stream().findFirst().orElse(null);
    }

    private static List<DepartureMeetingPoint> query(JdbcTemplate jdbc, String sql, Object... args) {
        return jdbc.query(sql, (rs, index) -> new DepartureMeetingPoint(rs.getString("address"), rs.getString("landmark"),
                readTime(rs.getString("arrival_time")), rs.getString("directions_url"), rs.getString("revision_key")), args);
    }

    private static LocalTime readTime(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalTime.parse(value.strip());
        } catch (DateTimeParseException invalidLegacyTime) {
            return null;
        }
    }
}
