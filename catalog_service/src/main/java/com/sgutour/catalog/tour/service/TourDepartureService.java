package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.common.exception.AppException;
import com.sgutour.catalog.common.exception.ErrorCode;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import com.sgutour.catalog.pricing.service.TourPriceService;
import com.sgutour.catalog.tour.dto.request.TourDepartureRequest;
import com.sgutour.catalog.tour.dto.response.DepartureCapacityResponse;
import com.sgutour.catalog.tour.dto.response.TourDepartureResponse;
import com.sgutour.catalog.tour.dto.response.UpcomingDepartureResponse;
import com.sgutour.catalog.tour.entity.Tour;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.operations.MeetingPointService;
import com.sgutour.catalog.tour.repository.TourDepartureRepository;
import com.sgutour.catalog.tour.repository.TourRepository;
import com.sgutour.catalog.tour.repository.VehicleRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class TourDepartureService {
    private static final int MAX_DEPARTURE_ROWS = 500;

    private final TourDepartureRepository tourDepartureRepository;
    private final TourRepository tourRepository;
    private final TourPriceService pricingService;
    private final DepartureCapacityReader capacityReader;
    private final ApplicationEventPublisher events;
    private final OperationAudit audit;
    private final MeetingPointService meetingPoints;
    private final VehicleRepository vehicles;
    private final CatalogAdminAuditEvents adminAudit;
    private final TransactionTemplate transactions;
    private CatalogDepartureEventOutbox departureOutbox;

    @Value("${app.booking.sales-cutoff:PT4H}")
    private Duration salesCutoff = Duration.ofHours(4);

    @Autowired
    public TourDepartureService(
            TourDepartureRepository tourDepartureRepository,
            TourRepository tourRepository,
            TourPriceService pricingService,
            DepartureCapacityReader capacityReader,
            ApplicationEventPublisher events,
            OperationAudit audit,
            MeetingPointService meetingPoints,
            VehicleRepository vehicles,
            CatalogAdminAuditEvents adminAudit,
            PlatformTransactionManager transactionManager) {
        this.tourDepartureRepository = tourDepartureRepository;
        this.tourRepository = tourRepository;
        this.pricingService = pricingService;
        this.capacityReader = capacityReader;
        this.events = events;
        this.audit = audit;
        this.meetingPoints = meetingPoints;
        this.vehicles = vehicles;
        this.adminAudit = adminAudit;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Autowired(required = false)
    public void setDepartureOutbox(CatalogDepartureEventOutbox departureOutbox) {
        this.departureOutbox = departureOutbox;
    }

    public record UpcomingPage(List<UpcomingDepartureResponse> items, boolean hasNext) {}

    public UpcomingPage upcoming(int page) {
        return upcoming(page, null);
    }

    public UpcomingPage upcoming(int page, LocalDate day) {
        if (page < 0 || page > 10000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trang lịch khởi hành không hợp lệ");
        }
        var from = now();
        var through = from.plusDays(7);
        if (day != null) {
            var start = day.atStartOfDay();
            var end = day.plusDays(1).atStartOfDay();
            if (start.isAfter(from)) from = start;
            if (end.isBefore(through)) through = end;
        }
        if (!from.isBefore(through)) return new UpcomingPage(List.of(), false);
        var upcoming = tourDepartureRepository.findUpcoming(from, through, PageRequest.of(page, 5));
        return new UpcomingPage(upcoming.getContent(), upcoming.hasNext());
    }

    @Transactional(readOnly = true)
    public DepartureCapacityResponse capacity(int id) {
        var departure = tourDepartureRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành"));
        return capacityResponse(departure, capacityReader.read(departure, now()));
    }

    private TourDeparture locked(int id) {
        return tourDepartureRepository.lockById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch khởi hành"));
    }

    @Transactional
    public void assertTourHasNoHistory(int tourId) {
        var ids = tourDepartureRepository.findByTourId(tourId).stream().map(TourDeparture::getId).sorted().toList();
        for (int id : ids) {
            var departure = locked(id);
            if (capacityReader.read(departure, now()).relatedHistory()) {
                conflict("Tour có lịch sử booking hoặc dời lịch; không xóa dữ liệu lịch sử này");
            }
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    private DepartureCapacityResponse capacityResponse(TourDeparture d, DepartureCapacityReader.State state) {
        var issues = state.issues();
        boolean mismatch = issues.contains(DepartureCapacityReader.CAPACITY_MISMATCH);
        var blockingIssues = issues.stream()
                .filter(issue -> !DepartureCapacityReader.CAPACITY_MISMATCH.equals(issue))
                .toList();
        return new DepartureCapacityResponse(d.getId(), d.getTour().getId(), d.getTourCode(),
                d.getDepartureDate(), d.getReturnDate(), d.getCapacity(), d.getAvailableSeats(), d.getVersion(),
                state.paidSeats(), state.heldSeats(), state.overdueHolds(), state.historyCount(),
                false, d.getCapacity() == null || mismatch, issues, blockingIssues, state.warnings());
    }

    private static void conflict(String reason) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    private static void validateDates(LocalDateTime departure, LocalDateTime back) {
        if (departure == null || back == null || !departure.isAfter(now()) || !back.isAfter(departure)) {
            throw new IllegalArgumentException("Ngày đi phải ở tương lai và ngày về phải sau ngày đi");
        }
    }

    private static int validCapacity(Integer capacity) {
        if (capacity == null || capacity < 1 || capacity > 32767) {
            throw new IllegalArgumentException("Tổng sức chứa phải từ 1 đến 32767 người");
        }
        return capacity;
    }

    public TourDepartureResponse getTourDepartureById(int id) {
        TourDeparture tourDeparture = tourDepartureRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.TOUR_DEPARTURE_NOT_FOUND));
        if (isAnonymousCaller() && !isPubliclyListable(tourDeparture)) {
            throw new AppException(ErrorCode.TOUR_DEPARTURE_NOT_FOUND);
        }
        TourDepartureResponse response = toResponse(tourDeparture);
        response.setTourPrice(PriceBatchLoader.oneOrNullDirect(
                tourDeparture.getTour().getTourPriceId(), pricingService::getPriceById));
        return response;
    }

    private boolean isPubliclyListable(TourDeparture departure) {
        return "OPEN".equals(departure.getOperationalStatus()) && departure.getDepartureDate().isAfter(now());
    }

    private static boolean isAnonymousCaller() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken;
    }

    public List<TourDepartureResponse> getAllTourDeparture() {
        List<TourDeparture> allDepartures = tourDepartureRepository
                .findAll(PageRequest.of(0, MAX_DEPARTURE_ROWS, Sort.by(Sort.Direction.DESC, "id")))
                .getContent();

        List<Long> departurePriceIds = allDepartures.stream()
                .map(td -> td.getTour().getTourPriceId())
                .distinct()
                .toList();

        List<TourPriceResponse> depPriceList = PriceBatchLoader.loadAvailableDirect(
                departurePriceIds, pricingService::getPricesBatch);

        Map<Long, TourPriceResponse> depPriceMap = depPriceList.stream()
                .collect(Collectors.toMap(TourPriceResponse::getId, p -> p, (first, ignored) -> first));

        return allDepartures.stream()
                .map(td -> {
                    TourDepartureResponse tdResp = toResponse(td);
                    tdResp.setTourPrice(depPriceMap.get(td.getTour().getTourPriceId()));
                    return tdResp;
                })
                .toList();
    }

    public List<TourDepartureResponse> getTourDepartureByTourId(int id) {
        List<TourDeparture> departures = tourDepartureRepository.findOpenFutureByTourIds(List.of(id), now());
        List<Long> priceIds = departures.stream().map(td -> td.getTour().getTourPriceId()).distinct().toList();
        Map<Long, TourPriceResponse> prices = PriceBatchLoader.loadAvailableDirect(priceIds, pricingService::getPricesBatch)
                .stream()
                .collect(Collectors.toMap(TourPriceResponse::getId, price -> price, (first, ignored) -> first));
        return departures.stream().map(tourDeparture -> {
            TourDepartureResponse response = toResponse(tourDeparture);
            response.setTourPrice(prices.get(tourDeparture.getTour().getTourPriceId()));
            return response;
        }).collect(Collectors.toList());
    }

    List<TourDepartureResponse> calendarWithPrice(int tourId, TourPriceResponse price) {
        return tourDepartureRepository.findOpenFutureByTourIds(List.of(tourId), now()).stream()
                .map(departure -> {
                    var response = toResponse(departure);
                    response.setTourPrice(price);
                    return response;
                }).toList();
    }

    public List<TourDepartureResponse> getTourDepartureHistory(int id) {
        List<TourDeparture> departures = tourDepartureRepository.findByTourId(id,
                PageRequest.of(0, MAX_DEPARTURE_ROWS, Sort.by(Sort.Direction.DESC, "departureDate")));
        List<Long> priceIds = departures.stream().map(td -> td.getTour().getTourPriceId()).distinct().toList();
        Map<Long, TourPriceResponse> prices = PriceBatchLoader.loadAvailableDirect(priceIds, pricingService::getPricesBatch)
                .stream()
                .collect(Collectors.toMap(TourPriceResponse::getId, price -> price, (first, ignored) -> first));
        return departures.stream().map(tourDeparture -> {
            TourDepartureResponse response = toResponse(tourDeparture);
            response.setTourPrice(prices.get(tourDeparture.getTour().getTourPriceId()));
            return response;
        }).toList();
    }

    public Map<Integer, List<TourDepartureResponse>> getDeparturesByTourIdsWithPrice(List<Integer> tourIds) {
        if (tourIds == null || tourIds.isEmpty()) return Map.of();
        List<TourDeparture> allDepartures = tourDepartureRepository.findOpenFutureByTourIds(tourIds, now());

        List<Long> departurePriceIds = allDepartures.stream()
                .map(td -> td.getTour().getTourPriceId())
                .distinct()
                .toList();

        List<TourPriceResponse> depPriceList = PriceBatchLoader.loadAvailableDirect(
                departurePriceIds, pricingService::getPricesBatch);

        Map<Long, TourPriceResponse> depPriceMap = depPriceList.stream()
                .collect(Collectors.toMap(TourPriceResponse::getId, p -> p, (first, ignored) -> first));

        return allDepartures.stream()
                .map(td -> {
                    TourDepartureResponse tdResp = toResponse(td);
                    tdResp.setTourPrice(depPriceMap.get(td.getTour().getTourPriceId()));
                    return tdResp;
                })
                .collect(Collectors.groupingBy(TourDepartureResponse::getTourId));
    }

    public TourDepartureResponse create(TourDepartureRequest tourDepartureRequest) {
        validateDates(tourDepartureRequest.getDepartureDate(), tourDepartureRequest.getReturnDate());
        int total = validCapacity(tourDepartureRequest.getCapacity());
        if (tourDepartureRequest.getAvailableSeats() != null) {
            throw new IllegalArgumentException("Nhập tổng sức chứa, không gửi số chỗ còn lại");
        }
        String requestedVehicleId = tourDepartureRequest.getVehicleId() == null || tourDepartureRequest.getVehicleId().isBlank()
                ? null : tourDepartureRequest.getVehicleId().strip();
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return transactions.execute(status -> {
            Tour tour = tourRepository.lockForItinerary(tourDepartureRequest.getTourId())
                    .orElseThrow(() -> new AppException(ErrorCode.TOUR_NOT_FOUND));
            if (tourDepartureRepository.existsByTourIdAndDepartureDate(tour.getId(), tourDepartureRequest.getDepartureDate())) {
                conflict("Tour đã có lịch khởi hành vào thời điểm này");
            }

            String operatingVehicleId;
            if (requestedVehicleId != null) {
                operatingVehicleId = vehicles.findById(requestedVehicleId)
                        .filter(vehicle -> vehicle.getCapacity() != null && vehicle.getCapacity() > 0)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Chọn xe có sức chứa đã được cấu hình."))
                        .getId();
            } else {
                operatingVehicleId = tour.getVehicle() != null ? tour.getVehicle().getId() : null;
            }

            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("ddMMyy");
            String formattedDate = tourDepartureRequest.getDepartureDate().format(formatter);
            String vehicleSuffix = operatingVehicleId != null ? operatingVehicleId
                    : (tour.getVehicle() != null ? tour.getVehicle().getId() : "");

            TourDeparture tourDeparture = TourDeparture.builder()
                    .tourCode(tour.getTourProgram() + "-" +
                            String.format("%03d", countTourDeparturesOfTour(tour.getId()) + 1) + "-" +
                            formattedDate +
                            vehicleSuffix)
                    .departureDate(tourDepartureRequest.getDepartureDate())
                    .returnDate(tourDepartureRequest.getReturnDate())
                    .availableSeats((short) total)
                    .capacity(total)
                    .operatingVehicleId(operatingVehicleId)
                    .operationalStatus("DRAFT")
                    .tour(tour)
                    .build();

            TourDeparture saved = tourDepartureRepository.save(tourDeparture);
            if (adminAudit != null) {
                var after = new LinkedHashMap<String, Object>();
                after.put("operationalStatus", saved.getOperationalStatus());
                after.put("capacity", saved.getCapacity());
                after.put("operatingVehicleId", saved.getOperatingVehicleId());
                adminAudit.record(actor, "DEPARTURE_CREATED", "OPERATIONS", "DEPARTURE", saved.getId(),
                        departureLabel(saved), "Tạo lịch khởi hành nháp", null, null, after);
            }
            if (departureOutbox != null) {
                departureOutbox.enqueueCreated(saved);
            }
            events.publishEvent(new CatalogChangedEvent("departure.created:" + saved.getId()));
            AfterCommit.run(() -> events.publishEvent(new TourDeparturesChangedEvent()),
                    "Cannot evict the random tour cache after creating departure " + saved.getId());
            return toResponse(saved);
        });
    }

    public TourDepartureResponse update(int id, TourDepartureRequest request) {
        if (request.getAvailableSeats() != null) {
            throw new IllegalArgumentException("Không cập nhật trực tiếp số chỗ còn lại; hãy tải form sức chứa mới");
        }
        int total = validCapacity(request.getCapacity());
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return transactions.execute(status -> {
            var departure = locked(id);
            if (request.getExpectedVersion() == null || request.getExpectedVersion() != departure.getVersion()) {
                conflict("Dữ liệu chuyến đi đã thay đổi. Vui lòng tải lại trước khi lưu");
            }
            if (!departure.getDepartureDate().isAfter(now())) {
                conflict("Chuyến đã khởi hành; giữ lịch cũ để tra cứu");
            }
            if (request.getTourId() != 0 && request.getTourId() != departure.getTour().getId()) {
                conflict("Không chuyển lịch khởi hành sang tour khác");
            }
            var state = capacityReader.read(departure, now());
            var blocking = state.issues().stream()
                    .filter(issue -> !(request.isConfirmCapacity() && DepartureCapacityReader.CAPACITY_MISMATCH.equals(issue)))
                    .toList();
            if (!blocking.isEmpty()) conflict(String.join("; ", blocking));
            if (departure.getCapacity() == null && !request.isConfirmCapacity()) {
                conflict("Cần xác nhận tổng sức chứa thực tế cho lịch cũ trước khi lưu");
            }
            var nextDate = request.getDepartureDate() == null ? departure.getDepartureDate() : request.getDepartureDate();
            var nextReturn = request.getReturnDate() == null ? departure.getReturnDate() : request.getReturnDate();
            boolean datesChanged = !nextDate.equals(departure.getDepartureDate()) || !nextReturn.equals(departure.getReturnDate());
            if (datesChanged) {
                conflict("Không đổi ngày/giờ trực tiếp. Chỉ dời chuyến bằng quy trình sự cố bắt buộc và xác nhận của khách");
            }
            if (!Set.of("OPEN", "DRAFT").contains(departure.getOperationalStatus())) {
                conflict("Lịch đang có sự cố; xử lý tại mục dời lịch");
            }
            validateDates(nextDate, nextReturn);
            if (total < state.occupied()) {
                conflict("Tổng sức chứa không thể nhỏ hơn " + state.occupied() + " chỗ đã thanh toán/đang giữ");
            }
            Integer prevCapacity = departure.getCapacity();
            Short prevAvailable = departure.getAvailableSeats();
            String previous = prevCapacity + " tổng chỗ / " + prevAvailable + " chỗ còn";
            departure.setDepartureDate(nextDate);
            departure.setReturnDate(nextReturn);
            departure.setCapacity(total);
            departure.setAvailableSeats((short) (total - state.occupied()));
            TourDeparture saved = tourDepartureRepository.saveAndFlush(departure);
            if (audit != null) {
                audit.record("CAPACITY", id, previous,
                        saved.getCapacity() + " tổng chỗ / " + saved.getAvailableSeats() + " chỗ còn");
            }
            if (adminAudit != null) {
                var before = new LinkedHashMap<String, Object>();
                before.put("capacity", prevCapacity);
                before.put("availableSeats", prevAvailable);
                var after = new LinkedHashMap<String, Object>();
                after.put("capacity", saved.getCapacity());
                after.put("availableSeats", saved.getAvailableSeats());
                adminAudit.record(actor, "DEPARTURE_CAPACITY_UPDATED", "OPERATIONS", "DEPARTURE", id,
                        departureLabel(saved), "Cập nhật sức chứa lịch khởi hành", null, before, after);
            }
            if (departureOutbox != null) {
                departureOutbox.enqueueUpdated(saved, "CAPACITY_UPDATED");
            }
            events.publishEvent(new CatalogChangedEvent("departure.updated:" + id));
            AfterCommit.run(() -> events.publishEvent(new TourDeparturesChangedEvent()),
                    "Cannot evict the random tour cache after updating departure " + saved.getId());
            return toResponse(saved);
        });
    }

    public TourDepartureResponse open(int id) {
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return transactions.execute(status -> {
            var departure = locked(id);
            if ("OPEN".equals(departure.getOperationalStatus())) return toResponse(departure);
            if (!"DRAFT".equals(departure.getOperationalStatus()) || !departure.getDepartureDate().isAfter(now())) {
                conflict("Chỉ mở bán lịch nháp chưa đến giờ khởi hành.");
            }
            meetingPoints.requireValidPickup(id);
            departure.setOperationalStatus("OPEN");
            var saved = tourDepartureRepository.saveAndFlush(departure);
            if (adminAudit != null) {
                adminAudit.record(actor, "DEPARTURE_OPENED", "OPERATIONS", "DEPARTURE", saved.getId(),
                        departureLabel(saved), "Mở bán lịch khởi hành", null,
                        Map.of("operationalStatus", "DRAFT"), Map.of("operationalStatus", "OPEN"));
            }
            if (departureOutbox != null) {
                departureOutbox.enqueueUpdated(saved, "OPENED");
            }
            events.publishEvent(new CatalogChangedEvent("departure.opened:" + id));
            AfterCommit.run(() -> events.publishEvent(new TourDeparturesChangedEvent()),
                    "Cannot evict the random tour cache after opening departure " + id);
            return toResponse(saved);
        });
    }

    public TourDepartureResponse assignVehicle(int id, String vehicleId) {
        String normalizedVehicleId = vehicleId == null || vehicleId.isBlank() ? null : vehicleId.strip();
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return transactions.execute(status -> {
            var departure = locked(id);
            if (!Set.of("OPEN", "DRAFT", "REPLACEMENT_ONLY").contains(departure.getOperationalStatus())
                    || !departure.getReturnDate().isAfter(now())) {
                conflict("Không thể đổi xe của lịch đã kết thúc hoặc đang xử lý sự cố.");
            }
            if (normalizedVehicleId != null && vehicles.findById(normalizedVehicleId)
                    .filter(vehicle -> vehicle.getCapacity() != null && vehicle.getCapacity() > 0).isEmpty()) {
                conflict("Chọn xe có sức chứa đã được cấu hình.");
            }
            if (Objects.equals(departure.getOperatingVehicleId(), normalizedVehicleId)) {
                return toResponse(departure);
            }
            String previous = departure.getOperatingVehicleId();
            departure.setOperatingVehicleId(normalizedVehicleId);
            var saved = tourDepartureRepository.saveAndFlush(departure);
            if (audit != null) audit.record("VEHICLE_ASSIGNMENT", id, previous, normalizedVehicleId);
            if (adminAudit != null) {
                var before = new LinkedHashMap<String, Object>();
                before.put("operatingVehicleId", previous);
                var after = new LinkedHashMap<String, Object>();
                after.put("operatingVehicleId", normalizedVehicleId);
                adminAudit.record(actor, "VEHICLE_ASSIGNED", "OPERATIONS", "DEPARTURE", id,
                        departureLabel(saved),
                        normalizedVehicleId == null ? "Gỡ xe khỏi chuyến" : "Phân công xe phục vụ chuyến",
                        null, before, after);
            }
            if (departureOutbox != null) {
                departureOutbox.enqueueVehicleUpdated(saved, previous);
            }
            return toResponse(saved);
        });
    }

    private static String departureLabel(TourDeparture departure) {
        String code = departure.getTourCode();
        return code == null || code.isBlank() ? "Chuyến #" + departure.getId() : "Chuyến " + code;
    }

    public int countTourDeparturesOfTour(int tourId) {
        return tourDepartureRepository.countByTourId(tourId);
    }

    private TourDepartureResponse toResponse(TourDeparture tourDeparture) {
        return TourDepartureResponse.builder()
                .id(tourDeparture.getId())
                .tourCode(tourDeparture.getTourCode())
                .departureDate(tourDeparture.getDepartureDate())
                .bookingCloseAt(tourDeparture.getDepartureDate().minus(salesCutoff)
                        .atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toOffsetDateTime())
                .returnDate(tourDeparture.getReturnDate())
                .availableSeats(tourDeparture.getAvailableSeats())
                .capacity(tourDeparture.getCapacity())
                .operationalStatus(tourDeparture.getOperationalStatus())
                .operatingVehicleId(tourDeparture.getOperatingVehicleId())
                .version(tourDeparture.getVersion())
                .tourId(tourDeparture.getTour().getId())
                .build();
    }
}
