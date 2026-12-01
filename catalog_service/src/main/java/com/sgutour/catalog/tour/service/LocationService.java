package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.util.ImageUploadPolicy;
import com.sgutour.catalog.file.service.FileService;
import com.sgutour.catalog.tour.dto.request.LocationRequest;
import com.sgutour.catalog.tour.dto.response.LocationResponse;
import com.sgutour.catalog.tour.entity.Location;
import com.sgutour.catalog.tour.enums.LocationType;
import com.sgutour.catalog.tour.repository.LocationRepository;
import com.sgutour.catalog.tour.repository.TourRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LocationService {
    private static final int MAX_REFERENCE_ROWS = 1000;

    private final LocationRepository locationRepository;
    private final TourRepository tours;
    private final FileService fileService;

    public LocationResponse createLocation(LocationRequest request) {
        Location location = locationRepository.save(Location.builder()
                .city(request.getCity())
                .img("")
                .type(request.getType())
                .build());
        if (request.getImg() != null && !request.getImg().isEmpty()) {
            try {
                location.setImg(uploadImage(request.getImg(), location.getId()));
            } catch (RuntimeException failure) {
                locationRepository.delete(location);
                throw failure;
            }
            location = locationRepository.save(location);
        }
        return toResponse(location);
    }

    public LocationResponse updateLocation(int id, LocationRequest request) {
        Location location = locationRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy địa điểm"));
        if (location.getType() != request.getType() && tours.countReferencingLocation(id) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Địa điểm đang được tour sử dụng; không đổi loại khi còn tham chiếu");
        }
        location.setCity(request.getCity());
        location.setType(request.getType());
        if (request.getImg() != null && !request.getImg().isEmpty()) {
            String uploaded = uploadImage(request.getImg(), id);
            if (!uploaded.isBlank()) {
                location.setImg(uploaded);
            }
        }
        return toResponse(locationRepository.save(location));
    }

    private String uploadImage(MultipartFile image, Integer locationId) {
        if (image == null || image.isEmpty()) return "";
        ImageUploadPolicy.validate(List.of(image));
        try {
            var response = fileService.uploadFile(image, locationId);
            return response == null || response.getUrl() == null ? "" : response.getUrl();
        } catch (IOException | RuntimeException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Không thể tải ảnh địa điểm lên, vui lòng thử lại", failure);
        }
    }

    public List<LocationResponse> getAllLocation() {
        return locationRepository.findAll(PageRequest.of(0, MAX_REFERENCE_ROWS))
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public List<LocationResponse> getAllDepartureLocations() {
        return locationRepository.findByType(LocationType.DEPARTURE)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public List<LocationResponse> getAllDestinationLocations() {
        return locationRepository.findByType(LocationType.DESTINATION)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public List<LocationResponse> searchDepartureLocations(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return locationRepository.findByTypeAndCityContainsIgnoreCase(LocationType.DEPARTURE, keyword)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public List<LocationResponse> searchDestinationLocations(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return locationRepository.findByTypeAndCityContainsIgnoreCase(LocationType.DESTINATION, keyword)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public List<LocationResponse> attractiveDestinationLocations() {
        return locationRepository.findRandom7Locations()
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    private LocationResponse toResponse(Location location) {
        return LocationResponse.builder()
                .id(location.getId())
                .city(location.getCity())
                .img(location.getImg())
                .type(location.getType())
                .build();
    }
}
