package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.tour.dto.request.LocationRequest;
import com.sgutour.catalog.tour.dto.response.LocationResponse;
import com.sgutour.catalog.tour.service.LocationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("locations")
@RequiredArgsConstructor
public class LocationController {
    private final LocationService locationService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<LocationResponse> createLocation(@Valid @ModelAttribute LocationRequest request) {
        return ApiResponse.<LocationResponse>builder()
                .result(locationService.createLocation(request))
                .message("Created Successfully")
                .build();
    }

    @PutMapping("/{id}")
    public ApiResponse<LocationResponse> updateLocation(@PathVariable int id, @Valid @ModelAttribute LocationRequest request) {
        return ApiResponse.<LocationResponse>builder()
                .result(locationService.updateLocation(id, request))
                .message("Updated Successfully")
                .build();
    }

    @GetMapping("/all")
    public ApiResponse<List<LocationResponse>> getAllLocation() {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.getAllLocation())
                .message("Fetched All Locations")
                .build();
    }

    @GetMapping("/departures")
    public ApiResponse<List<LocationResponse>> getAllDepartureLocations() {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.getAllDepartureLocations())
                .message("Fetched All Departure Locations")
                .build();
    }

    @GetMapping("/destinations")
    public ApiResponse<List<LocationResponse>> getAllDestinationLocations() {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.getAllDestinationLocations())
                .message("Fetched All Destination Locations")
                .build();
    }

    @GetMapping("/departures/search")
    public ApiResponse<List<LocationResponse>> searchDepartureLocations(@RequestParam(name = "keyword") String keyword) {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.searchDepartureLocations(keyword))
                .message("Searched departure locations successfully")
                .build();
    }

    @GetMapping("/destinations/search")
    public ApiResponse<List<LocationResponse>> searchDestinationLocations(@RequestParam(name = "keyword") String keyword) {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.searchDestinationLocations(keyword))
                .message("Searched destination locations successfully")
                .build();
    }

    @GetMapping("/destinations/attractive")
    public ApiResponse<List<LocationResponse>> attractiveDestinationLocations() {
        return ApiResponse.<List<LocationResponse>>builder()
                .result(locationService.attractiveDestinationLocations())
                .message("List attractive destination locations successfully")
                .build();
    }
}
