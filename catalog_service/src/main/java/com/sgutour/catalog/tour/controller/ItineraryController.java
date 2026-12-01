package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.tour.dto.request.ItineraryRequest;
import com.sgutour.catalog.tour.dto.response.ItineraryResponse;
import com.sgutour.catalog.tour.service.ItineraryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("itineraries")
@RequiredArgsConstructor
public class ItineraryController {
    private final ItineraryService itineraryService;

    @GetMapping("/{id}")
    public ApiResponse<ItineraryResponse> getById(@PathVariable int id) {
        return ApiResponse.<ItineraryResponse>builder()
                .result(itineraryService.getById(id))
                .message("Got successfully")
                .build();
    }

    @GetMapping("/tour/{tourId}")
    public ApiResponse<List<ItineraryResponse>> getByTourId(@PathVariable int tourId) {
        return ApiResponse.<List<ItineraryResponse>>builder()
                .result(itineraryService.getByTourId(tourId))
                .message("Fetched successfully")
                .build();
    }

    @GetMapping("/all")
    public ApiResponse<List<ItineraryResponse>> getAll() {
        return ApiResponse.<List<ItineraryResponse>>builder()
                .result(itineraryService.getAll())
                .message("Fetched successfully")
                .build();
    }

    @PostMapping
    public ApiResponse<ItineraryResponse> create(@Valid @RequestBody ItineraryRequest request) {
        return ApiResponse.<ItineraryResponse>builder()
                .result(itineraryService.create(request))
                .message("Created successfully")
                .build();
    }

    @PutMapping("/{id}")
    public ApiResponse<ItineraryResponse> update(@PathVariable int id, @Valid @RequestBody ItineraryRequest request) {
        return ApiResponse.<ItineraryResponse>builder()
                .result(itineraryService.update(id, request))
                .message("Updated successfully")
                .build();
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable int id) {
        itineraryService.delete(id);
        return ApiResponse.<Void>builder()
                .message("Deleted successfully")
                .build();
    }
}
