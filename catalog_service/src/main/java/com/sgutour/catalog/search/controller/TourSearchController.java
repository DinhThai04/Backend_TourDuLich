package com.sgutour.catalog.search.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.search.dto.TourDocument;
import com.sgutour.catalog.search.service.TourSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/tours")
@RequiredArgsConstructor
public class TourSearchController {
    private final TourSearchService service;

    @PostMapping("/sync")
    public ApiResponse<TourSearchService.SyncResult> sync() {
        return ApiResponse.<TourSearchService.SyncResult>builder()
                .result(service.sync())
                .message("Catalog synchronized")
                .build();
    }

    @GetMapping
    public ApiResponse<Iterable<TourDocument>> getAll(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.<Iterable<TourDocument>>builder()
                .result(service.findAll(page, size))
                .message("Get successfully")
                .build();
    }

    @GetMapping("/search")
    public ApiResponse<Page<TourDocument>> filterTours(
            @RequestParam(required = false) String destinationLocation,
            @RequestParam(required = false) String basePrice,
            @RequestParam(required = false) String departureDate,
            @RequestParam(required = false) String q,
            @RequestParam int page,
            @RequestParam int size) {
        Page<TourDocument> result = service.filterByDestinationAndPriceAndDate(
                destinationLocation, basePrice, departureDate, q, page, size);
        return ApiResponse.<Page<TourDocument>>builder()
                .message("Filter successfully")
                .result(result)
                .build();
    }
}
