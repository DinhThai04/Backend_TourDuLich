package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.tour.advice.AdviceLocations;
import com.sgutour.catalog.tour.dto.internal.HoldSeatsRequest;
import com.sgutour.catalog.tour.dto.internal.HoldSeatsResponse;
import com.sgutour.catalog.tour.dto.internal.InternalDepartureBatchRequest;
import com.sgutour.catalog.tour.dto.internal.InternalDepartureCapacityResponse;
import com.sgutour.catalog.tour.dto.internal.ReleaseHoldResponse;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.operations.DepartureMeetingPoint;
import com.sgutour.catalog.tour.repository.TourDepartureRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class InternalDepartureService {

    private final TourDepartureRepository tourDepartureRepository;
    private final DepartureCapacityReader capacityReader;
    private final JdbcTemplate jdbc;
    private final AdviceLocations adviceLocations;
    private final ApplicationEventPublisher events;

    @Value("${app.booking.sales-cutoff:PT4H}")
    private Duration salesCutoff = Duration.ofHours(4);

    public InternalDepartureService(TourDepartureRepository tourDepartureRepository,
                                    DepartureCapacityReader capacityReader,
                                    JdbcTemplate jdbc,
                                    AdviceLocations adviceLocations) {
        this(tourDepartureRepository, capacityReader, jdbc, adviceLocations, null);
    }

    @Autowired
    public InternalDepartureService(TourDepartureRepository tourDepartureRepository,
                                    DepartureCapacityReader capacityReader,
                                    JdbcTemplate jdbc,
                                    AdviceLocations adviceLocations,
                                    ApplicationEventPublisher events) {
        this.tourDepartureRepository = tourDepartureRepository;
        this.capacityReader = capacityReader;
        this.jdbc = jdbc;
        this.adviceLocations = adviceLocations;
        this.events = events;
    }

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
            var row = new LinkedHashMap<String, Object>();
            row.put("id", id);
            row.put("tourId", rs.getInt("tour_id"));
            row.put("title", rs.getString("tour_title"));
            row.put("region", region == null ? "UNKNOWN" : region.name());
            row.put("departure", rs.getTimestamp("departure_date").toLocalDateTime().toString());
            row.put("returns", rs.getTimestamp("return_date").toLocalDateTime().toString());
            row.put("code", rs.getString("tour_code"));
            row.put("operationalStatus", rs.getString("operational_status"));
            row.put("vehicleId", Objects.toString(rs.getString("operating_vehicle_id"), ""));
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
        DepartureCapacityReader.State state = capacityReader.read(departure, LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")));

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
        Map<String, Object> payload = new LinkedHashMap<>();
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

    @Transactional(readOnly = true)
    public ResponseEntity<List<Map<String, Object>>> getDeparturesBatch(InternalDepartureBatchRequest request) {
        if (request == null || request.departureIds() == null || request.departureIds().isEmpty()) {
            return ResponseEntity.ok(List.of());
        }
        if (request.departureIds().size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Tối đa 100 lịch khởi hành mỗi lần truy vấn batch.");
        }
        var uniqueIds = new LinkedHashSet<Integer>();
        for (Integer id : request.departureIds()) {
            if (id != null && id > 0) {
                uniqueIds.add(id);
            }
        }
        if (uniqueIds.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }
        List<Integer> orderedIds = new ArrayList<>(uniqueIds);
        String placeholders = orderedIds.stream().map(ignored -> "?").collect(Collectors.joining(","));

        Map<Integer, Map<String, Object>> byId = new LinkedHashMap<>();
        jdbc.query("""
                SELECT d.id, d.tour_id, t.tour_title, d.tour_code, d.departure_date, d.return_date,
                       d.operational_status, d.capacity, d.available_seats,
                       dest.city AS destination_city,
                       COALESCE(d.operating_vehicle_id, t.vehicle_id) AS effective_vehicle_id,
                       v.vehicle_type, v.capacity AS vehicle_capacity
                FROM tour_departure d
                JOIN tour t ON t.id = d.tour_id
                LEFT JOIN location dest ON dest.id = t.destination_id
                LEFT JOIN vehicles v ON v.id = COALESCE(d.operating_vehicle_id, t.vehicle_id)
                WHERE d.id IN (%s)
                """.formatted(placeholders), rs -> {
            int depId = rs.getInt("id");
            var row = new LinkedHashMap<String, Object>();
            row.put("departureId", depId);
            row.put("id", depId);
            row.put("tourId", rs.getInt("tour_id"));
            row.put("tourName", Objects.toString(rs.getString("tour_title"), ""));
            row.put("tourCode", Objects.toString(rs.getString("tour_code"), ""));
            var startTs = rs.getTimestamp("departure_date");
            var endTs = rs.getTimestamp("return_date");
            row.put("startAt", startTs == null ? null : startTs.toLocalDateTime().toString());
            row.put("endAt", endTs == null ? null : endTs.toLocalDateTime().toString());
            row.put("status", Objects.toString(rs.getString("operational_status"), "OPEN"));
            Object capObj = rs.getObject("capacity");
            row.put("capacity", capObj instanceof Number n ? n.intValue() : null);
            Object availObj = rs.getObject("available_seats");
            row.put("availableSeats", availObj instanceof Number n ? n.intValue() : null);
            row.put("destinationCity", rs.getString("destination_city"));
            row.put("vehicleId", rs.getString("effective_vehicle_id"));
            row.put("vehicleType", rs.getString("vehicle_type"));
            Object vCapObj = rs.getObject("vehicle_capacity");
            row.put("vehicleCapacity", vCapObj instanceof Number n ? n.intValue() : null);
            byId.put(depId, row);
        }, orderedIds.toArray());

        if (byId.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }

        List<Integer> foundIds = new ArrayList<>(byId.keySet());
        var meetingPointsByDep = DepartureMeetingPoint.optionsByDepartureIds(jdbc, foundIds);

        List<Map<String, Object>> result = new ArrayList<>(foundIds.size());
        for (Integer id : orderedIds) {
            Map<String, Object> row = byId.get(id);
            if (row == null) continue;
            List<Map<String, Object>> pickups = meetingPointsByDep.getOrDefault(id, List.of())
                    .stream().map(this::batchPickupPayload).toList();
            row.put("primaryMeetingPoint", pickups.isEmpty() ? null : pickups.getFirst());
            row.put("meetingPoints", pickups);
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    private Map<String, Object> batchPickupPayload(DepartureMeetingPoint point) {
        Map<String, Object> pickup = new LinkedHashMap<>();
        String time = point.arrivalTime() == null ? null : point.arrivalTime().toString();
        pickup.put("address", point.address());
        pickup.put("landmark", point.landmark());
        pickup.put("gatherTime", time);
        pickup.put("arrivalTime", time);
        pickup.put("mapsUrl", point.directionsUrl());
        pickup.put("directionsUrl", point.directionsUrl());
        pickup.put("revisionKey", point.revisionKey());
        pickup.put("confirmationKey", point.confirmationKey());
        return pickup;
    }

    private Map<String, Object> pickupPayload(DepartureMeetingPoint point) {
        Map<String, Object> pickup = new LinkedHashMap<>();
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
                "title", Objects.toString(rs.getString("title"), "")), id);
    }

    @Transactional
    public ResponseEntity<HoldSeatsResponse> holdSeats(Integer id, HoldSeatsRequest request) {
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
            try {
                bookingId = Integer.valueOf(request.getBookingId().trim());
            } catch (NumberFormatException invalid) {
                return ResponseEntity.badRequest().build();
            }
            if (bookingId <= 0) return ResponseEntity.badRequest().build();
        }
        if (bookingId != null && bookingId > 0) {
            var active = jdbc.queryForList("""
                    SELECT seats FROM departure_hold WHERE departure_id=? AND booking_id=?
                    AND status IN ('HELD','CHECKOUT','CONFIRMED','PAID')
                    """, id, bookingId);
            if (!active.isEmpty()) {
                if (active.size() != 1 || ((Number) active.getFirst().get("seats")).intValue() != requestedSeats) {
                    return ResponseEntity.status(409).build();
                }
                return ResponseEntity.ok(HoldSeatsResponse.builder()
                        .departureId(id).seatsHeld(requestedSeats)
                        .availableSeatsAfterHold(departure.getAvailableSeats())
                        .version((int) departure.getVersion())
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

        DepartureCapacityReader.State state = capacityReader.read(departure, LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")));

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
                """, UUID.randomUUID().toString(), id, parsedBookingId, requestedSeats, holdExpires, holdNow);

        publishCatalogChanged("departure.hold:" + id);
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
        TourDeparture departure = tourDepartureRepository.lockById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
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
    public ResponseEntity<ReleaseHoldResponse> releaseHold(Integer id, Integer seats, Integer bookingId) {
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
            if (active.size() != 1 || ((Number) active.getFirst().get("seats")).intValue() != seats) {
                return ResponseEntity.status(409).build();
            }
            jdbc.update("UPDATE departure_hold SET status='RELEASED',version=version+1 WHERE hold_id=?", active.getFirst().get("hold_id"));
        }

        Integer capacity = departure.getCapacity() != null ? departure.getCapacity() : 32767;
        Integer newAvailable = Math.min(capacity, departure.getAvailableSeats() + seats);

        departure.setAvailableSeats(newAvailable.shortValue());
        departure.setVersion(departure.getVersion() + 1);
        TourDeparture saved = tourDepartureRepository.saveAndFlush(departure);

        publishCatalogChanged("departure.release:" + id);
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
    public ResponseEntity<Void> updateOperationalStatus(Integer id, String status) {
        if (!Set.of("OPEN", "SUSPENDED", "CANCELLED").contains(status)) {
            return ResponseEntity.badRequest().build();
        }
        Optional<TourDeparture> departureOpt = tourDepartureRepository.lockById(id);
        if (departureOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        TourDeparture departure = departureOpt.get();
        if (status.equals(departure.getOperationalStatus())) return ResponseEntity.ok().build();
        if ("OPEN".equals(status)) {
            DepartureMeetingPoint.requireValidPickup(jdbc, id);
        }
        departure.setOperationalStatus(status);
        departure.setVersion(departure.getVersion() + 1);
        tourDepartureRepository.saveAndFlush(departure);
        publishCatalogChanged("departure.status:" + id);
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
        publishCatalogChanged("departure.replacement:" + created.getId());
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

    private void publishCatalogChanged(String reason) {
        if (events != null) {
            events.publishEvent(new CatalogChangedEvent(reason));
        }
    }
}
