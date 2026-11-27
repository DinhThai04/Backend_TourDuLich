package com.example.tour_service.service;

import com.example.tour_service.operations.DepartureMeetingPoint;
import com.example.tour_service.dto.internal.HoldSeatsRequest;
import com.example.tour_service.dto.internal.HoldSeatsResponse;
import com.example.tour_service.dto.internal.InternalDepartureCapacityResponse;
import com.example.tour_service.dto.internal.ReleaseHoldResponse;
import com.example.tour_service.entity.TourDeparture;
import com.example.tour_service.repository.TourDepartureRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class InternalDepartureService {

    private final TourDepartureRepository tourDepartureRepository;
    private final DepartureCapacityReader capacityReader;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final com.example.tour_service.advice.AdviceLocations adviceLocations;

    @Value("${app.booking.sales-cutoff:PT4H}")
    private Duration salesCutoff = Duration.ofHours(4);

    @Transactional(readOnly = true)
    public List<Map<String, Object>> reportDepartures() {
        var meetingPointsByDeparture = DepartureMeetingPoint.allOptionsByDeparture(jdbc);
        return jdbc.query("""
                SELECT d.id, d.tour_id, d.departure_date, d.return_date, d.tour_code, d.operational_status,
                       d.operating_vehicle_id, v.capacity AS vehicle_capacity, t.tour_title, l.city
                FROM tour_departure d JOIN tour t ON t.id=d.tour_id
                LEFT JOIN location l ON l.id=t.destination_id
                LEFT JOIN vehicles v ON v.id=d.operating_vehicle_id
                """, (rs, index) -> {
            int id = rs.getInt("id");
            var region = adviceLocations.region(rs.getString("city"));
            var row = new java.util.LinkedHashMap<String, Object>();
            row.put("id", id);
            row.put("tourId", rs.getInt("tour_id"));
            row.put("title", rs.getString("tour_title"));
            row.put("region", region == null ? "UNKNOWN" : region.name());
            row.put("departure", rs.getTimestamp("departure_date").toLocalDateTime().toString());
            row.put("returns", rs.getTimestamp("return_date").toLocalDateTime().toString());
            row.put("code", rs.getString("tour_code"));
            row.put("operationalStatus", rs.getString("operational_status"));
            row.put("vehicleId", java.util.Objects.toString(rs.getString("operating_vehicle_id"), ""));
            row.put("vehicleCapacity", rs.getInt("vehicle_capacity"));
            row.put("meeting_points", meetingPointsByDeparture.getOrDefault(id, List.of()).stream()
                    .map(this::pickupPayload).toList());
            return row;
        });
    }

    @Transactional(readOnly = true)
    public ResponseEntity<InternalDepartureCapacityResponse> getCapacity(Integer id) {
        Optional<TourDeparture> departureOpt = tourDepartureRepository.findById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        TourDeparture departure = departureOpt.get();
        DepartureCapacityReader.State state = capacityReader.read(departure, LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")));

        InternalDepartureCapacityResponse response = InternalDepartureCapacityResponse.builder()
                .departureId(departure.getId())
                .tourId(departure.getTour().getId())
                .tourCode(departure.getTourCode())
                .departureDate(departure.getDepartureDate())
                .returnDate(departure.getReturnDate())
                .capacity(departure.getCapacity() != null ? departure.getCapacity().shortValue() : null)
                .availableSeats(departure.getAvailableSeats())
                .version((int) departure.getVersion())
                .paidSeats(state.paidSeats())
                .heldSeats(state.heldSeats())
                .overdueHolds(state.overdueHolds())
                .historyCount(state.historyCount())
                .hasHistory(state.relatedHistory())
                .capacityMismatch(state.issues().contains(DepartureCapacityReader.CAPACITY_MISMATCH))
                .issues(state.issues())
                .blockingIssues(state.issues().stream()
                        .filter(issue -> !DepartureCapacityReader.CAPACITY_MISMATCH.equals(issue))
                        .toList())
                .warnings(state.warnings())
                .build();

        return ResponseEntity.ok(response);
    }

    @Transactional(readOnly = true)
    public ResponseEntity<Map<String, Object>> getDeparture(Integer id) {
        var departure = tourDepartureRepository.findById(id);
        if (departure.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        TourDeparture d = departure.get();
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("id", d.getId());
        payload.put("tour_id", d.getTour().getId());
        payload.put("tour_price_id", d.getTour().getTourPriceId());
        payload.put("tour_title", d.getTour().getTourTitle() != null ? d.getTour().getTourTitle() : "");
        payload.put("tour_code", d.getTourCode() != null ? d.getTourCode() : "");
        payload.put("departure_date", d.getDepartureDate());
        payload.put("return_date", d.getReturnDate() != null ? d.getReturnDate() : d.getDepartureDate());
        payload.put("capacity", d.getCapacity() != null ? d.getCapacity() : 0);
        payload.put("available_seats", d.getAvailableSeats() != null ? d.getAvailableSeats() : 0);
        payload.put("operational_status", d.getOperationalStatus() != null ? d.getOperationalStatus() : "OPEN");
        payload.put("version", d.getVersion());
        var pickupOptions = DepartureMeetingPoint.options(jdbc, id).stream().map(this::pickupPayload).toList();
        payload.put("meeting_points", pickupOptions);
        if (!pickupOptions.isEmpty()) payload.put("meeting_point", pickupOptions.getFirst());
        return ResponseEntity.ok(payload);
    }

    private Map<String, Object> pickupPayload(DepartureMeetingPoint point) {
        Map<String, Object> pickup = new java.util.LinkedHashMap<>();
        pickup.put("revisionKey", point.revisionKey());
        pickup.put("address", point.address());
        pickup.put("landmark", point.landmark());
        pickup.put("arrivalTime", point.arrivalTime() == null ? null : point.arrivalTime().toString());
        pickup.put("directionsUrl", point.directionsUrl());
        pickup.put("confirmationKey", point.confirmationKey());
        return pickup;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> departureItinerary(int id) {
        return jdbc.query("""
                SELECT i.id,i.day_number,i.title FROM itinerary i
                JOIN tour_departure d ON d.tour_id=i.tour_id WHERE d.id=? ORDER BY i.day_number,i.id
                """, (rs, index) -> Map.of("id", rs.getInt("id"), "day", rs.getInt("day_number"),
                "title", java.util.Objects.toString(rs.getString("title"), "")), id);
    }

    @Transactional
    public ResponseEntity<HoldSeatsResponse> holdSeats(
            Integer id,
            HoldSeatsRequest request) {

        Optional<TourDeparture> departureOpt = tourDepartureRepository.lockById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        TourDeparture departure = departureOpt.get();
        Integer requestedSeats = request.getSeats();
        if (requestedSeats == null || requestedSeats <= 0) {
            return ResponseEntity.badRequest().body(HoldSeatsResponse.builder()
                    .departureId(id)
                    .success(false)
                    .message("Số chỗ giữ phải lớn hơn 0")
                    .build());
        }

        Integer bookingId = null;
        if (request.getBookingId() != null) {
            try { bookingId = Integer.valueOf(request.getBookingId().trim()); }
            catch (NumberFormatException invalid) { return ResponseEntity.badRequest().build(); }
            if (bookingId <= 0) return ResponseEntity.badRequest().build();
        }
        if (bookingId != null && bookingId > 0) {
            var active = jdbc.queryForList("""
                    SELECT seats FROM departure_hold WHERE departure_id=? AND booking_id=?
                    AND status IN ('HELD','CHECKOUT','CONFIRMED','PAID')
                    """, id, bookingId);
            if (!active.isEmpty()) {
                if (active.size() != 1 || ((Number) active.getFirst().get("seats")).intValue() != requestedSeats)
                    return ResponseEntity.status(409).build();
                return ResponseEntity.ok(HoldSeatsResponse.builder().departureId(id).seatsHeld(requestedSeats)
                        .availableSeatsAfterHold(departure.getAvailableSeats()).version((int) departure.getVersion())
                        .success(true).message("Đã giữ chỗ trước đó").build());
            }
        }

        LocalDateTime holdNow = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        LocalDateTime holdExpires = request.getExpiresAt() != null ? request.getExpiresAt() : holdNow.plusMinutes(15);
        if (request.getPickupConfirmationKey() != null) {
            var bookingCloseAt = departure.getDepartureDate().minus(salesCutoff);
            if (!holdNow.isBefore(bookingCloseAt) || !holdExpires.isAfter(holdNow) || holdExpires.isAfter(bookingCloseAt)) {
                return ResponseEntity.status(409).build();
            }
            var stops = DepartureMeetingPoint.options(jdbc, id);
            var key = request.getPickupConfirmationKey();
            boolean matches = stops.isEmpty() ? key.isEmpty() : stops.stream().anyMatch(p -> p.confirmationKey().equals(key));
            if (!matches) return ResponseEntity.status(409).build();
        }

        DepartureCapacityReader.State state = capacityReader.read(departure, LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")));

        if (!"OPEN".equals(departure.getOperationalStatus())) {
            return ResponseEntity.badRequest().body(HoldSeatsResponse.builder()
                    .departureId(id)
                    .success(false)
                    .message("Lịch khởi hành không ở trạng thái OPEN")
                    .build());
        }

        if (state.issues().stream().anyMatch(issue -> !DepartureCapacityReader.CAPACITY_MISMATCH.equals(issue))) {
            return ResponseEntity.badRequest().body(HoldSeatsResponse.builder()
                    .departureId(id)
                    .success(false)
                    .message("Có vấn đề chặn việc giữ chỗ: " + String.join("; ", state.issues()))
                    .build());
        }

        if (departure.getAvailableSeats() < requestedSeats) {
            return ResponseEntity.badRequest().body(HoldSeatsResponse.builder()
                    .departureId(id)
                    .success(false)
                    .message("Không đủ chỗ trống. Còn: " + departure.getAvailableSeats())
                    .build());
        }

        departure.setAvailableSeats((short) (departure.getAvailableSeats() - requestedSeats));
        departure.setVersion(departure.getVersion() + 1);
        TourDeparture saved = tourDepartureRepository.saveAndFlush(departure);

        int parsedBookingId = bookingId == null ? 0 : bookingId;
        jdbc.update("""
                INSERT INTO departure_hold (hold_id, departure_id, booking_id, seats, status, expires_at, version, created_at)
                VALUES (?, ?, ?, ?, 'HELD', ?, 0, ?)
                """, java.util.UUID.randomUUID().toString(), id, parsedBookingId, requestedSeats, holdExpires, holdNow);

        return ResponseEntity.ok(HoldSeatsResponse.builder()
                .departureId(id)
                .seatsHeld(requestedSeats)
                .availableSeatsAfterHold(saved.getAvailableSeats())
                .version((int) saved.getVersion())
                .success(true)
                .message("Đã giữ chỗ thành công")
                .build());
    }

    @Transactional
    public ResponseEntity<Void> confirmHold(Integer id, Integer bookingId) {
        TourDeparture departure = tourDepartureRepository.lockById(id).orElseThrow(
                () -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        var holds = jdbc.queryForList("""
                SELECT hold_id,status FROM departure_hold WHERE departure_id=? AND booking_id=?
                AND status IN ('HELD','CHECKOUT','CONFIRMED','PAID')
                """, id, bookingId);
        if (holds.size() != 1) return ResponseEntity.status(409).build();
        var hold = holds.getFirst();
        if (List.of("HELD", "CHECKOUT").contains(hold.get("status"))) {
            jdbc.update("UPDATE departure_hold SET status='CONFIRMED',version=version+1 WHERE hold_id=?", hold.get("hold_id"));
            departure.setVersion(departure.getVersion() + 1);
            tourDepartureRepository.saveAndFlush(departure);
        }
        return ResponseEntity.ok().build();
    }

    @Transactional
    public ResponseEntity<ReleaseHoldResponse> releaseHold(
            Integer id,
            Integer seats,
            Integer bookingId) {

        Optional<TourDeparture> departureOpt = tourDepartureRepository.lockById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        TourDeparture departure = departureOpt.get();

        if (seats == null || seats <= 0) {
            return ResponseEntity.badRequest().body(ReleaseHoldResponse.builder()
                    .departureId(id)
                    .success(false)
                    .message("Số chỗ giải phóng phải lớn hơn 0")
                    .build());
        }

        if (bookingId != null && bookingId > 0) {
            var active = jdbc.queryForList("""
                    SELECT hold_id,seats FROM departure_hold WHERE departure_id=? AND booking_id=?
                    AND status IN ('HELD','CHECKOUT','CONFIRMED','PAID')
                    """, id, bookingId);
            if (active.isEmpty()) {
                return ResponseEntity.ok(ReleaseHoldResponse.builder().departureId(id).seatsReleased(0)
                        .availableSeatsAfterRelease(departure.getAvailableSeats()).version((int) departure.getVersion())
                        .success(true).message("Giữ chỗ đã được giải phóng hoặc chưa được ghi nhận").build());
            }
            if (active.size() != 1 || ((Number) active.getFirst().get("seats")).intValue() != seats)
                return ResponseEntity.status(409).build();
            jdbc.update("UPDATE departure_hold SET status='RELEASED',version=version+1 WHERE hold_id=?", active.getFirst().get("hold_id"));
        }

        Integer capacity = departure.getCapacity() != null ? departure.getCapacity() : 32767;
        Integer newAvailable = Math.min(capacity, departure.getAvailableSeats() + seats);

        departure.setAvailableSeats(newAvailable.shortValue());
        departure.setVersion(departure.getVersion() + 1);
        TourDeparture saved = tourDepartureRepository.saveAndFlush(departure);

        return ResponseEntity.ok(ReleaseHoldResponse.builder()
                .departureId(id)
                .seatsReleased(seats)
                .availableSeatsAfterRelease(saved.getAvailableSeats())
                .version((int) saved.getVersion())
                .success(true)
                .message("Đã giải phóng chỗ thành công")
                .build());
    }

    @Transactional(readOnly = true)
    public ResponseEntity<Map<String, Object>> hasUserHistory(Long userId) {
        // Reviews are owned by auth_service (sgu_auth); sgu_tour holds no user-owned history rows.
        return ResponseEntity.ok(Map.of("hasHistory", false));
    }

    @Transactional(readOnly = true)
    public ResponseEntity<List<Map<String, Object>>> getDeparturesByTour(Integer tourId) {
        List<Map<String, Object>> result = tourDepartureRepository.findByTourId(tourId).stream()
                .map(d -> Map.<String, Object>of(
                        "id", d.getId(),
                        "tour_id", d.getTour().getId(),
                        "tour_code", d.getTourCode(),
                        "departure_date", d.getDepartureDate(),
                        "return_date", d.getReturnDate(),
                        "capacity", d.getCapacity() != null ? d.getCapacity() : 0,
                        "available_seats", d.getAvailableSeats(),
                        "operational_status", d.getOperationalStatus(),
                        "version", d.getVersion()
                ))
                .toList();
        return ResponseEntity.ok(result);
    }

    @Transactional
    public ResponseEntity<Void> updateOperationalStatus(
            Integer id,
            String status) {
        if (!java.util.Set.of("OPEN", "SUSPENDED", "CANCELLED").contains(status))
            return ResponseEntity.badRequest().build();
        Optional<TourDeparture> departureOpt = tourDepartureRepository.lockById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        TourDeparture departure = departureOpt.get();
        if (status.equals(departure.getOperationalStatus())) return ResponseEntity.ok().build();
        if ("OPEN".equals(status))
            DepartureMeetingPoint.requireValidPickup(jdbc, id);
        departure.setOperationalStatus(status);
        departure.setVersion(departure.getVersion() + 1);
        tourDepartureRepository.saveAndFlush(departure);
        return ResponseEntity.ok().build();
    }

    @Transactional
    public ResponseEntity<Map<String, Object>> createReplacement(Map<String, Object> req) {
        int tourId = ((Number) req.get("tourId")).intValue();
        String tourCode = String.valueOf(req.get("tourCode"));
        LocalDateTime departureDate = LocalDateTime.parse(String.valueOf(req.get("departureDate")));
        LocalDateTime returnDate = LocalDateTime.parse(String.valueOf(req.get("returnDate")));
        int capacity = ((Number) req.get("capacity")).intValue();
        var tour = tourDepartureRepository.findByTourId(tourId).stream()
                .map(TourDeparture::getTour)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Tour not found: " + tourId));
        var created = tourDepartureRepository.saveAndFlush(TourDeparture.builder()
                .tour(tour)
                .tourCode(tourCode)
                .departureDate(departureDate)
                .returnDate(returnDate)
                .availableSeats((short) capacity)
                .capacity(capacity)
                .operatingVehicleId(tour.getVehicle() != null ? tour.getVehicle().getId() : null)
                .operationalStatus("REPLACEMENT_ONLY")
                .build());
        return ResponseEntity.ok(Map.of(
                "id", created.getId(),
                "tour_id", tourId,
                "tour_code", created.getTourCode(),
                "departure_date", created.getDepartureDate(),
                "return_date", created.getReturnDate(),
                "capacity", created.getCapacity(),
                "available_seats", created.getAvailableSeats(),
                "operational_status", created.getOperationalStatus(),
                "version", created.getVersion()
        ));
    }

    @Transactional
    public ResponseEntity<Void> incrementVersion(Integer id) {
        Optional<TourDeparture> departureOpt = tourDepartureRepository.lockById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        TourDeparture departure = departureOpt.get();
        departure.setVersion(departure.getVersion() + 1);
        tourDepartureRepository.saveAndFlush(departure);
        return ResponseEntity.ok().build();
    }
}