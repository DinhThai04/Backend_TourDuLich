package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.common.exception.AppException;
import com.sgutour.catalog.common.exception.ErrorCode;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.util.ImageUploadPolicy;
import com.sgutour.catalog.file.dto.response.FileResponse;
import com.sgutour.catalog.file.dto.response.TourFileResponse;
import com.sgutour.catalog.file.service.FileService;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import com.sgutour.catalog.pricing.service.TourPriceService;
import com.sgutour.catalog.tour.dto.request.TourRequest;
import com.sgutour.catalog.tour.dto.request.TourSearchRequest;
import com.sgutour.catalog.tour.dto.request.UpdateTourRequest;
import com.sgutour.catalog.tour.dto.response.LocationResponse;
import com.sgutour.catalog.tour.dto.response.TourDepartureResponse;
import com.sgutour.catalog.tour.dto.response.TourResponse;
import com.sgutour.catalog.tour.dto.response.VehicleResponse;
import com.sgutour.catalog.tour.entity.Location;
import com.sgutour.catalog.tour.entity.Tour;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.entity.Vehicle;
import com.sgutour.catalog.tour.enums.LocationType;
import com.sgutour.catalog.tour.repository.ItineraryRepository;
import com.sgutour.catalog.tour.repository.LocationRepository;
import com.sgutour.catalog.tour.repository.TourRepository;
import com.sgutour.catalog.tour.repository.TourSpecification;
import com.sgutour.catalog.tour.repository.VehicleRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

@Service
public class TourService {

    private static final int MAX_CATALOGUE_SIZE = 200;
    private static final int RANDOM_POOL_SIZE = 4;

    @Value("${app.tour-cache.random-ttl-ms:0}")
    private long randomToursTtlMs = 0;

    @Value("${spring.data.web.pageable.max-page-size:50}")
    private int maxPageSize = 50;

    private final AtomicReference<CachedRandomTours> randomTours = new AtomicReference<>();

    private final TourRepository tourRepository;
    private final ItineraryRepository itineraryRepository;
    private final LocationRepository locationRepository;
    private final VehicleRepository vehicleRepository;
    private final TourPriceService pricingService;
    private final FileService fileService;
    private final TourImageCache tourImageCache;
    private final TourDepartureService tourDepartureService;
    private final TransactionTemplate transactions;
    private final JdbcTemplate jdbc;
    private final CatalogAdminAuditEvents adminAudit;
    private final ApplicationEventPublisher events;

    public TourService(TourRepository tourRepository,
                       ItineraryRepository itineraryRepository,
                       LocationRepository locationRepository,
                       VehicleRepository vehicleRepository,
                       TourPriceService pricingService,
                       FileService fileService,
                       TourImageCache tourImageCache,
                       TourDepartureService tourDepartureService,
                       TransactionTemplate transactions,
                       JdbcTemplate jdbc,
                       CatalogAdminAuditEvents adminAudit) {
        this(tourRepository, itineraryRepository, locationRepository, vehicleRepository,
                pricingService, fileService, tourImageCache, tourDepartureService,
                transactions, jdbc, adminAudit, null);
    }

    @Autowired
    public TourService(TourRepository tourRepository,
                       ItineraryRepository itineraryRepository,
                       LocationRepository locationRepository,
                       VehicleRepository vehicleRepository,
                       TourPriceService pricingService,
                       FileService fileService,
                       TourImageCache tourImageCache,
                       TourDepartureService tourDepartureService,
                       TransactionTemplate transactions,
                       JdbcTemplate jdbc,
                       CatalogAdminAuditEvents adminAudit,
                       ApplicationEventPublisher events) {
        this.tourRepository = tourRepository;
        this.itineraryRepository = itineraryRepository;
        this.locationRepository = locationRepository;
        this.vehicleRepository = vehicleRepository;
        this.pricingService = pricingService;
        this.fileService = fileService;
        this.tourImageCache = tourImageCache;
        this.tourDepartureService = tourDepartureService;
        this.transactions = transactions;
        this.jdbc = jdbc;
        this.adminAudit = adminAudit;
        this.events = events;
    }

    public TourResponse getTourById(int id) {
        Tour tour = tourRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.TOUR_NOT_FOUND));
        TourResponse response = toResponse(tour);
        response.setImageIds(loadImages().getOrDefault(String.valueOf(id), List.of()));
        return response;
    }

    public List<TourResponse> getAllTours() {
        return enrichList(tourRepository.findAll(
                PageRequest.of(0, MAX_CATALOGUE_SIZE, Sort.by(Sort.Direction.DESC, "id"))).getContent());
    }

    private Map<String, List<String>> loadImages() {
        return tourImageCache.byTourId();
    }

    public TourResponse createTour(TourRequest request) {
        ImageUploadPolicy.validate(request.getFiles());
        Location departure = locationRepository.findById(request.getDepartureLocationId())
                .orElseThrow(() -> new AppException(ErrorCode.LOCATION_NOT_FOUND));
        Location destination = locationRepository.findById(request.getDestinationLocationId())
                .orElseThrow(() -> new AppException(ErrorCode.LOCATION_NOT_FOUND));
        requireLocationTypes(departure, destination);
        Vehicle vehicle = vehicleRepository.findById(request.getVehicleId())
                .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_NOT_FOUND));

        TourPriceResponse selectedPrice = requirePrice(request.getTourPriceId());
        Tour tour = Tour.builder()
                .tourProgram(request.getTourProgram())
                .tourTitle(request.getTourTitle())
                .description(request.getDescription())
                .duration(request.getDuration())
                .basePrice(selectedPrice.getAdultPrice())
                .departureLocation(departure)
                .destinationLocation(destination)
                .vehicle(vehicle)
                .tourPriceId(request.getTourPriceId())
                .build();

        TourResponse response = withPricing(baseResponse(tour), selectedPrice, List.of());
        Tour saved = tourRepository.save(tour);
        response.setId(saved.getId());
        response.setImageIds(List.of());
        response.setImageUploadStatus("COMPLETE");
        if (request.getFiles() != null && !request.getFiles().isEmpty()) {
            try {
                var images = fileService.uploadImageTour(String.valueOf(saved.getId()), request.getFiles());
                List<String> urls = images.stream().map(FileResponse::getUrl).toList();
                tourImageCache.update(String.valueOf(saved.getId()), urls);
                response.setImageIds(urls);
            } catch (Exception e) {
                response.setImageUploadStatus("PENDING");
                response.setImageUploadMessage("Tour đã được tạo nhưng ảnh chưa hoàn tất. Hãy thử tải lại ảnh cho tour này");
            }
        }
        evictRandomTours();
        if (events != null) {
            events.publishEvent(new CatalogChangedEvent("tour.created:" + saved.getId()));
        }
        return response;
    }

    public TourResponse retryTourImages(int id, List<MultipartFile> files) {
        ImageUploadPolicy.validate(files);
        if (files == null || files.isEmpty()) throw new IllegalArgumentException("Vui lòng chọn ảnh để thử lại");
        var tour = tourRepository.findById(id).orElseThrow(() -> new AppException(ErrorCode.TOUR_NOT_FOUND));
        var response = toResponse(tour);
        List<FileResponse> images;
        try {
            images = fileService.uploadImageTour(String.valueOf(id), files);
        } catch (IOException e) {
            throw new IllegalStateException("Không thể tải ảnh tour lên", e);
        }
        List<String> urls = images.stream().map(FileResponse::getUrl).toList();
        tourImageCache.update(String.valueOf(id), urls);
        response.setImageIds(urls);
        response.setImageUploadStatus("COMPLETE");
        evictRandomTours();
        return response;
    }

    public TourResponse updateTour(int id, UpdateTourRequest request) {
        ImageUploadPolicy.validate(request.getFiles());
        if (!tourRepository.existsById(id)) {
            throw new AppException(ErrorCode.TOUR_NOT_FOUND);
        }

        Location departureLocation = locationRepository.findById(request.getDepartureLocationId())
                .orElseThrow(() -> new AppException(ErrorCode.LOCATION_NOT_FOUND));
        Location destinationLocation = locationRepository.findById(request.getDestinationLocationId())
                .orElseThrow(() -> new AppException(ErrorCode.LOCATION_NOT_FOUND));
        requireLocationTypes(departureLocation, destinationLocation);
        Vehicle vehicle = vehicleRepository.findById(request.getVehicleId())
                .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_NOT_FOUND));
        requireDurationCoversItinerary(id, request.getDuration());

        TourPriceResponse selectedPrice = requirePrice(request.getTourPriceId());
        List<String> uploadedImages = editImages(id, request);

        Tour saved = transactions.execute(tx -> {
            Tour existingTour = tourRepository.lockForItinerary(id)
                    .orElseThrow(() -> new AppException(ErrorCode.TOUR_NOT_FOUND));
            requireDurationCoversItinerary(id, request.getDuration());
            if (uploadedImages != null) {
                List<String> applied = uploadedImages;
                AfterCommit.onRollback(
                        () -> tourImageCache.update(String.valueOf(id), applied),
                        "Tour " + id + " gallery was applied by file-service but the update rolled back;"
                                + " cache resync failed");
            }
            existingTour.setBasePrice(selectedPrice.getAdultPrice());
            existingTour.setTourProgram(request.getTourProgram());
            existingTour.setTourTitle(request.getTourTitle());
            existingTour.setDescription(request.getDescription());
            existingTour.setDuration(request.getDuration());
            existingTour.setDepartureLocation(departureLocation);
            existingTour.setDestinationLocation(destinationLocation);
            existingTour.setVehicle(vehicle);
            existingTour.setTourPriceId(request.getTourPriceId());
            Tour updated = tourRepository.save(existingTour);
            if (events != null) {
                events.publishEvent(new CatalogChangedEvent("tour.updated:" + id));
            }
            return updated;
        });

        TourResponse response = withPricing(baseResponse(saved), selectedPrice,
                tourDepartureService.getTourDepartureByTourId(id));
        if (uploadedImages != null) {
            AfterCommit.run(() -> tourImageCache.update(String.valueOf(id), uploadedImages),
                    "Cannot cache the new gallery of tour " + id);
            response.setImageIds(uploadedImages);
        } else {
            response.setImageIds(loadImages().getOrDefault(String.valueOf(id), List.of()));
        }
        AfterCommit.run(this::evictRandomTours, "Cannot evict the random tour cache");
        return response;
    }

    private List<String> editImages(int id, UpdateTourRequest request) {
        boolean changesImages = (request.getFiles() != null && !request.getFiles().isEmpty())
                || (request.getUrl() != null && !request.getUrl().isEmpty());
        if (!changesImages) return null;

        List<String> removed = request.getUrl() == null ? List.of() : request.getUrl();
        List<MultipartFile> uploads = request.getFiles() == null || request.getFiles().isEmpty() ? null : request.getFiles();
        try {
            return fileService.editTourImages(String.valueOf(id), removed, uploads)
                    .stream()
                    .filter(image -> String.valueOf(id).equals(image.getTourId()))
                    .map(TourFileResponse::getUrl)
                    .filter(Objects::nonNull)
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Không thể cập nhật ảnh tour", e);
        }
    }

    private static void requireLocationTypes(Location departure, Location destination) {
        if (departure.getType() != LocationType.DEPARTURE
                || destination.getType() != LocationType.DESTINATION) {
            throw new IllegalArgumentException("Điểm khởi hành và điểm đến phải đúng loại địa điểm");
        }
    }

    private void requireDurationCoversItinerary(int tourId, int duration) {
        var lastDay = itineraryRepository.findTopByTourIdOrderByDayNumberDesc(tourId);
        if (lastDay != null && duration < lastDay.getDayNumber()) {
            throw new IllegalArgumentException("Thời lượng tour phải ít nhất " + lastDay.getDayNumber()
                    + " ngày để chứa lịch trình hiện có");
        }
    }

    public void deleteTour(int id) {
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        transactions.executeWithoutResult(status -> {
            Tour tour = tourRepository.lockForItinerary(id)
                    .orElseThrow(() -> new AppException(ErrorCode.TOUR_NOT_FOUND));

            tourDepartureService.assertTourHasNoHistory(id);
            jdbc.update("DELETE FROM tour_image_ids WHERE tour_id=?", id);
            String eventId = UUID.randomUUID().toString();
            String payload = "{\"tourId\":" + id + "}";
            jdbc.update("""
                    INSERT INTO tour_outbox (
                        event_id, event_type, aggregate_type, aggregate_id, aggregate_version,
                        payload, status, attempts, available_at, created_at
                    ) VALUES (?, 'tour.gallery.detach.requested.v1', 'TOUR', ?, 1, ?, 'PENDING', 0, NOW(6), NOW(6))
                    """, eventId, String.valueOf(id), payload);
            if (adminAudit != null) {
                adminAudit.record(actor, "TOUR_DELETED", "CONTENT", "TOUR", id, tour.getTourTitle(), "Xóa tour",
                        null, Map.of("title", tour.getTourTitle()), Map.of("deleted", true));
                for (var departure : tour.getTourDepartures() == null ? List.<TourDeparture>of() : tour.getTourDepartures()) {
                    String label = departure.getTourCode() == null ? "Chuyến #" + departure.getId() : "Chuyến " + departure.getTourCode();
                    adminAudit.record(actor, "DEPARTURE_DELETED", "OPERATIONS", "DEPARTURE", departure.getId(), label,
                            "Xóa lịch khởi hành thuộc tour", null, Map.of("tourId", id), Map.of("deleted", true));
                }
            }
            itineraryRepository.deleteByTourId(id);
            tourRepository.deleteById(id);
            if (events != null) {
                events.publishEvent(new CatalogChangedEvent("tour.deleted:" + id));
            }
            AfterCommit.run(() -> tourImageCache.update(String.valueOf(id), List.of()),
                    "Cannot clear cached images of deleted tour " + id);
            AfterCommit.run(this::evictRandomTours, "Cannot evict the random tour cache");
        });
    }

    public Page<TourResponse> searchTours(TourSearchRequest request, Pageable pageable) {
        if (pageable.getPageNumber() < 0 || pageable.getPageNumber() > 2_000
                || pageable.getPageSize() < 1 || pageable.getPageSize() > maxPageSize) {
            throw new IllegalArgumentException(
                    "Trang phải từ 0 đến 2000; mỗi trang từ 1 đến " + maxPageSize + " tour");
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        Specification<Tour> spec = TourSpecification.build(request, now);
        Page<Tour> toursPage;
        if ("dateSoon".equals(request.getSort())) {
            toursPage = tourRepository.findByEarliestDeparture(spec, pageable, now, request.getDepD());
        } else {
            String sortField;
            Sort.Direction direction;
            String sortRequest = (request.getSort() != null && !request.getSort().isEmpty())
                    ? request.getSort()
                    : "newest";
            switch (sortRequest) {
                case "priceLow" -> {
                    sortField = "basePrice";
                    direction = Sort.Direction.ASC;
                }
                case "priceHigh" -> {
                    sortField = "basePrice";
                    direction = Sort.Direction.DESC;
                }
                default -> {
                    sortField = "id";
                    direction = Sort.Direction.DESC;
                }
            }
            Sort sort = "id".equals(sortField)
                    ? Sort.by(direction, sortField)
                    : Sort.by(direction, sortField).and(Sort.by(Sort.Direction.ASC, "id"));

            Pageable newPageable = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
            toursPage = tourRepository.findAll(spec, newPageable);
        }
        return enrich(toursPage);
    }

    private TourPriceResponse requirePrice(Long id) {
        if (id == null) throw new IllegalArgumentException("Vui lòng chọn bảng giá");
        TourPriceResponse price;
        try {
            price = pricingService.getPriceById(id);
        } catch (AppException notFound) {
            throw new IllegalArgumentException("Bảng giá người lớn không hợp lệ", notFound);
        }
        if (price == null || price.getAdultPrice() == null || price.getAdultPrice().signum() <= 0) {
            throw new IllegalArgumentException("Bảng giá người lớn không hợp lệ");
        }
        return price;
    }

    private TourResponse toResponse(Tour tour) {
        TourPriceResponse price = PriceBatchLoader.oneOrNullDirect(tour.getTourPriceId(), pricingService::getPriceById);
        List<TourDepartureResponse> departures = tourDepartureService.calendarWithPrice(tour.getId(), price);
        return withPricing(baseResponse(tour), price, departures);
    }

    private TourResponse baseResponse(Tour tour) {
        return TourResponse.builder()
                .id(tour.getId())
                .tourProgram(tour.getTourProgram())
                .tourTitle(tour.getTourTitle())
                .description(tour.getDescription())
                .duration(tour.getDuration())
                .departureCity(LocationResponse.builder()
                        .id(tour.getDepartureLocation().getId())
                        .city(tour.getDepartureLocation().getCity())
                        .type(tour.getDepartureLocation().getType())
                        .build())
                .destinationCity(LocationResponse.builder()
                        .id(tour.getDestinationLocation().getId())
                        .city(tour.getDestinationLocation().getCity())
                        .type(tour.getDestinationLocation().getType())
                        .build())
                .basePrice(tour.getBasePrice())
                .vehicle(VehicleResponse.builder()
                        .id(tour.getVehicle().getId())
                        .name(tour.getVehicle().getVehicleType())
                        .build())
                .build();
    }

    private TourResponse withPricing(TourResponse response, TourPriceResponse price,
                                     List<TourDepartureResponse> departures) {
        response.setTourPrice(price);
        response.setDepartures(departures);
        if (price != null && price.getAdultPrice() != null) {
            response.setBasePrice(price.getAdultPrice());
        } else {
            response.setPriceStale(true);
        }
        return response;
    }

    private Page<TourResponse> enrich(Page<Tour> page) {
        List<Tour> tours = page.getContent();
        if (tours.isEmpty()) return page.map(this::baseResponse);
        Map<Long, TourPriceResponse> priceMap = loadPrices(tours);
        Map<Integer, List<TourDepartureResponse>> departuresMap = loadDepartures(tours);
        Map<String, List<String>> imagesMap = loadImages();
        return page.map(tour -> {
            TourResponse response = withPricing(baseResponse(tour), priceMap.get(tour.getTourPriceId()),
                    departuresMap.getOrDefault(tour.getId(), List.of()));
            response.setImageIds(imagesMap.getOrDefault(String.valueOf(tour.getId()), List.of()));
            return response;
        });
    }

    private Map<Long, TourPriceResponse> loadPrices(List<Tour> tours) {
        List<Long> priceIds = tours.stream()
                .map(Tour::getTourPriceId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return PriceBatchLoader.loadAvailableDirect(priceIds, pricingService::getPricesBatch)
                .stream()
                .collect(Collectors.toMap(TourPriceResponse::getId, price -> price, (first, ignored) -> first));
    }

    private Map<Integer, List<TourDepartureResponse>> loadDepartures(List<Tour> tours) {
        List<Integer> tourIds = tours.stream().map(Tour::getId).toList();
        return tourDepartureService.getDeparturesByTourIdsWithPrice(tourIds);
    }

    public List<TourResponse> getRandom3Tours(Integer excludeId) {
        CachedRandomTours cached = randomTours.get();
        List<TourResponse> tours;
        if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
            tours = cached.tours();
        } else {
            tours = List.copyOf(enrichList(tourRepository.findRandom3(PageRequest.of(0, RANDOM_POOL_SIZE))));
            if (randomToursTtlMs > 0) {
                randomTours.set(new CachedRandomTours(tours, System.currentTimeMillis() + randomToursTtlMs));
            }
        }
        return tours.stream()
                .filter(tour -> excludeId == null || !excludeId.equals(tour.getId()))
                .limit(3)
                .toList();
    }

    private void evictRandomTours() {
        randomTours.set(null);
    }

    @EventListener
    public void onDeparturesChanged(TourDeparturesChangedEvent event) {
        evictRandomTours();
    }

    private List<TourResponse> enrichList(List<Tour> tours) {
        if (tours.isEmpty()) return List.of();
        Map<Long, TourPriceResponse> priceMap = loadPrices(tours);
        Map<Integer, List<TourDepartureResponse>> departuresMap = loadDepartures(tours);
        Map<String, List<String>> imagesMap = loadImages();
        return tours.stream()
                .map(tour -> {
                    TourResponse response = withPricing(baseResponse(tour), priceMap.get(tour.getTourPriceId()),
                            departuresMap.getOrDefault(tour.getId(), List.of()));
                    response.setImageIds(imagesMap.getOrDefault(String.valueOf(tour.getId()), List.of()));
                    return response;
                })
                .collect(Collectors.toList());
    }

    private record CachedRandomTours(List<TourResponse> tours, long expiresAt) {}
}
