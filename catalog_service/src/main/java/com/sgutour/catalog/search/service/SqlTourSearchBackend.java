package com.sgutour.catalog.search.service;

import com.sgutour.catalog.search.dto.TourDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;

@Repository
public class SqlTourSearchBackend implements TourSearchBackend {
    private static final BigDecimal FIVE_MILLION = new BigDecimal("5000000");
    private static final BigDecimal TEN_MILLION = new BigDecimal("10000000");
    private static final BigDecimal TWENTY_MILLION = new BigDecimal("20000000");

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean fulltextEnabled;
    private volatile Boolean mySqlDetected;

    public SqlTourSearchBackend(JdbcTemplate jdbc) {
        this(jdbc, Clock.system(ZoneId.of("Asia/Ho_Chi_Minh")), true);
    }

    @Autowired
    public SqlTourSearchBackend(JdbcTemplate jdbc,
                                @Value("${app.search.fulltext-enabled:true}") boolean fulltextEnabled) {
        this(jdbc, Clock.system(ZoneId.of("Asia/Ho_Chi_Minh")), fulltextEnabled);
    }

    SqlTourSearchBackend(JdbcTemplate jdbc, Clock clock, boolean fulltextEnabled) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.fulltextEnabled = fulltextEnabled;
    }

    @Override
    public Page<TourDocument> findAll(PageRequest pageable) {
        return search(null, null, null, null, pageable);
    }

    @Override
    public int countAll() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM tour", Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public Page<TourDocument> search(String destinationLocation,
                                     String priceRange,
                                     String departureDate,
                                     String keyword,
                                     PageRequest pageable) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(clock);

        appendPriceCondition(where, params, priceRange);
        appendDestinationCondition(where, params, destinationLocation);
        appendKeywordCondition(where, params, keyword);
        appendDepartureDateCondition(where, params, departureDate, now);

        String fromJoins = """
                FROM tour t
                LEFT JOIN location dep ON dep.id = t.departure_location_id
                LEFT JOIN location dest ON dest.id = t.destination_id
                LEFT JOIN vehicles v ON v.id = t.vehicle_id
                LEFT JOIN prices p ON p.id = t.price_id
                """;

        Long total = jdbc.queryForObject("SELECT COUNT(*) " + fromJoins + where, Long.class, params.toArray());
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0L || pageable.getOffset() >= totalCount) {
            return new PageImpl<>(List.of(), pageable, totalCount);
        }

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(pageable.getPageSize());
        pageParams.add(pageable.getOffset());

        String selectSql = """
                SELECT t.id, t.tour_program, t.tour_title,
                       COALESCE(p.adult_price, t.base_price) AS effective_price,
                       dep.city AS departure_city,
                       dest.city AS destination_city,
                       v.vehicle_type AS vehicle
                """ + fromJoins + where + " ORDER BY t.id ASC LIMIT ? OFFSET ?";

        List<Map<String, Object>> rows = jdbc.queryForList(selectSql, pageParams.toArray());
        if (rows.isEmpty()) {
            return new PageImpl<>(List.of(), pageable, totalCount);
        }

        List<Integer> tourIds = rows.stream()
                .map(row -> ((Number) row.get("id")).intValue())
                .toList();
        Map<Integer, List<String>> datesByTour = loadFutureDepartureDates(tourIds, now);

        List<TourDocument> docs = rows.stream()
                .map(row -> {
                    int id = ((Number) row.get("id")).intValue();
                    BigDecimal price = toBigDecimal(row.get("effective_price"));
                    return new TourDocument(
                            id,
                            asString(row.get("tour_program")),
                            asString(row.get("tour_title")),
                            price,
                            asString(row.get("departure_city")),
                            asString(row.get("destination_city")),
                            asString(row.get("vehicle")),
                            datesByTour.getOrDefault(id, List.of())
                    );
                })
                .toList();

        return new PageImpl<>(docs, pageable, totalCount);
    }

    private void appendPriceCondition(StringBuilder where, List<Object> params, String priceRange) {
        if (priceRange == null || priceRange.isEmpty()) {
            where.append(" AND COALESCE(p.adult_price, t.base_price) >= 0 ");
            return;
        }
        switch (priceRange) {
            case "under5" -> {
                where.append(" AND COALESCE(p.adult_price, t.base_price) < ? ");
                params.add(FIVE_MILLION);
            }
            case "5to10" -> {
                where.append(" AND COALESCE(p.adult_price, t.base_price) >= ? AND COALESCE(p.adult_price, t.base_price) < ? ");
                params.add(FIVE_MILLION);
                params.add(TEN_MILLION);
            }
            case "10to20" -> {
                where.append(" AND COALESCE(p.adult_price, t.base_price) >= ? AND COALESCE(p.adult_price, t.base_price) < ? ");
                params.add(TEN_MILLION);
                params.add(TWENTY_MILLION);
            }
            case "over20" -> {
                where.append(" AND COALESCE(p.adult_price, t.base_price) >= ? ");
                params.add(TWENTY_MILLION);
            }
            default -> throw new IllegalArgumentException(
                    "Khoảng giá không hợp lệ; chọn một trong: under5, 5to10, 10to20, over20");
        }
    }

    private void appendDestinationCondition(StringBuilder where, List<Object> params, String destinationLocation) {
        if (destinationLocation == null || destinationLocation.isBlank()) {
            return;
        }
        where.append(" AND LOWER(dest.city) = LOWER(?) ");
        params.add(destinationLocation.trim());
    }

    private void appendKeywordCondition(StringBuilder where, List<Object> params, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        String trimmed = keyword.trim();
        String like = likePattern(trimmed);
        if (isMySql() && hasFulltextTokens(trimmed)) {
            where.append(" AND (MATCH(t.tour_title, t.description, t.tour_program) AGAINST (? IN NATURAL LANGUAGE MODE) "
                    + "OR LOWER(t.tour_title) LIKE ? ESCAPE '!' "
                    + "OR LOWER(dest.city) LIKE ? ESCAPE '!') ");
            params.add(trimmed);
            params.add(like);
            params.add(like);
        } else {
            where.append(" AND (LOWER(t.tour_title) LIKE ? ESCAPE '!' "
                    + "OR LOWER(t.description) LIKE ? ESCAPE '!' "
                    + "OR LOWER(t.tour_program) LIKE ? ESCAPE '!' "
                    + "OR LOWER(dest.city) LIKE ? ESCAPE '!') ");
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
    }

    private void appendDepartureDateCondition(StringBuilder where, List<Object> params, String departureDate, LocalDateTime now) {
        if (departureDate == null || departureDate.isBlank()) {
            return;
        }
        LocalDate parsed = LocalDate.parse(departureDate.trim());
        LocalDateTime startOfDay = parsed.atStartOfDay();
        LocalDateTime endOfDay = parsed.plusDays(1).atStartOfDay();
        where.append(" AND EXISTS (SELECT 1 FROM tour_departure td "
                + "WHERE td.tour_id = t.id AND td.operational_status = 'OPEN' "
                + "AND td.available_seats > 0 AND td.departure_date > ? "
                + "AND td.departure_date >= ? AND td.departure_date < ?) ");
        params.add(Timestamp.valueOf(now));
        params.add(Timestamp.valueOf(startOfDay));
        params.add(Timestamp.valueOf(endOfDay));
    }

    private Map<Integer, List<String>> loadFutureDepartureDates(List<Integer> tourIds, LocalDateTime now) {
        if (tourIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(tourIds.size(), "?"));
        List<Object> params = new ArrayList<>(tourIds);
        params.add(Timestamp.valueOf(now));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tour_id, departure_date FROM tour_departure "
                        + "WHERE tour_id IN (" + placeholders + ") "
                        + "AND operational_status = 'OPEN' AND available_seats > 0 AND departure_date > ? "
                        + "ORDER BY tour_id, departure_date",
                params.toArray());
        Map<Integer, SortedSet<String>> grouped = new HashMap<>();
        for (Map<String, Object> row : rows) {
            int tourId = ((Number) row.get("tour_id")).intValue();
            LocalDateTime dt = toLocalDateTime(row.get("departure_date"));
            if (dt != null) {
                grouped.computeIfAbsent(tourId, ignored -> new TreeSet<>()).add(dt.toLocalDate().toString());
            }
        }
        Map<Integer, List<String>> result = new HashMap<>();
        grouped.forEach((id, dates) -> result.put(id, List.copyOf(dates)));
        return result;
    }

    boolean isMySql() {
        if (!fulltextEnabled) return false;
        Boolean cached = mySqlDetected;
        if (cached != null) return cached;
        DataSource dataSource = jdbc.getDataSource();
        if (dataSource == null) {
            mySqlDetected = false;
            return false;
        }
        try (var conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            boolean isMysql = product != null && product.toLowerCase(Locale.ROOT).contains("mysql");
            mySqlDetected = isMysql;
            return isMysql;
        } catch (SQLException ex) {
            return false;
        }
    }

    static boolean hasFulltextTokens(String keyword) {
        String[] tokens = keyword.trim().split("\\s+");
        if (tokens.length == 0) return false;
        for (String token : tokens) {
            if (token.codePointCount(0, token.length()) < 3) {
                return false;
            }
        }
        return true;
    }

    static String likePattern(String value) {
        String escaped = value.toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    private static BigDecimal toBigDecimal(Object val) {
        if (val == null) return BigDecimal.ZERO;
        if (val instanceof BigDecimal bd) return bd;
        if (val instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return new BigDecimal(val.toString());
    }

    private static String asString(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    private static LocalDateTime toLocalDateTime(Object val) {
        if (val instanceof LocalDateTime dt) return dt;
        if (val instanceof Timestamp ts) return ts.toLocalDateTime();
        return null;
    }
}
