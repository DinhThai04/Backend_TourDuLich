package com.example.booking_service.reservation;

import com.example.booking_service.dto.response.BookingResponse;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import feign.FeignException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Phase 3.5: Resolves customer-visible guide card on confirmed bookings.
 * Non-null guide ONLY when <= 24h before departure, booking is CONFIRMED, and assignment is ACKNOWLEDGED.
 */
@Service
public class BookingGuideCardService {
    public record GuideInfo(BookingResponse.GuideCard guide, String guideAvailableAt) {}

    private final JdbcTemplate jdbc;
    private final TourInternalClient tours;
    private final AuthInternalClient accounts;
    private final Clock clock;

    public BookingGuideCardService(JdbcTemplate jdbc, TourInternalClient tours, AuthInternalClient accounts, Clock clock) {
        this.jdbc = jdbc;
        this.tours = tours;
        this.accounts = accounts;
        this.clock = clock;
    }

    public GuideInfo resolveForBooking(String bookingStatus, Integer departureId) {
        if (!"CONFIRMED".equals(bookingStatus) || departureId == null || departureId < 1) {
            return new GuideInfo(null, null);
        }
        record Row(int guideId, String status) {}
        Row assignment;
        try {
            assignment = jdbc.query("""
                    SELECT guide_account_id, COALESCE(status, 'ASSIGNED') AS status
                    FROM departure_guide_assignment WHERE departure_id=?
                    """, (rs, i) -> new Row(rs.getInt("guide_account_id"), rs.getString("status")), departureId)
                    .stream().findFirst().orElse(null);
        } catch (BadSqlGrammarException ignored) {
            return new GuideInfo(null, null);
        }
        if (assignment == null || !"ACKNOWLEDGED".equalsIgnoreCase(assignment.status())) {
            return new GuideInfo(null, null);
        }

        LocalDateTime departureAt = fetchDepartureStart(departureId);
        if (departureAt == null) {
            return new GuideInfo(null, null);
        }
        LocalDateTime availableAt = departureAt.minusHours(24);
        String availableAtIso = availableAt.toString();
        if (LocalDateTime.now(clock).isBefore(availableAt)) {
            return new GuideInfo(null, availableAtIso);
        }

        try {
            var batch = accounts.getTourGuidesBatch(Map.of("userIds", List.of(assignment.guideId())));
            if (batch == null || batch.isEmpty()) {
                return new GuideInfo(null, availableAtIso);
            }
            var profile = batch.getFirst();
            String displayName = profile.get("fullName") instanceof String s && !s.isBlank() ? s : "Hướng dẫn viên";
            String avatarUrl = profile.get("avatarUrl") instanceof String s ? s : null;
            String publicPhone = profile.get("publicPhone") instanceof String s ? s : null;
            return new GuideInfo(new BookingResponse.GuideCard(displayName, avatarUrl, publicPhone), availableAtIso);
        } catch (FeignException ignored) {
            return new GuideInfo(null, availableAtIso);
        }
    }

    private LocalDateTime fetchDepartureStart(int departureId) {
        try {
            var dep = tours.getDeparture(departureId);
            if (dep == null) return null;
            return BookingMailEvents.date(dep.get("departure_date") != null ? dep.get("departure_date") : dep.get("startAt"));
        } catch (FeignException ignored) {
            return null;
        }
    }
}
