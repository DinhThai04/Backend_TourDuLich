package com.sgutour.catalog.pricing.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.pricing.dto.request.TourPriceBatchRequest;
import com.sgutour.catalog.pricing.dto.request.TourPriceRequest;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import com.sgutour.catalog.pricing.service.TourPriceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/prices")
@RequiredArgsConstructor
public class TourPriceController {

    private final TourPriceService service;

    @PostMapping
    public ApiResponse<TourPriceResponse> create(@RequestBody TourPriceRequest request) {
        return ApiResponse.<TourPriceResponse>builder()
                .result(service.createPrice(request))
                .message("Created successfully")
                .build();
    }

    @PutMapping("/{id}")
    public ApiResponse<TourPriceResponse> update(@PathVariable Long id, @RequestBody TourPriceRequest request) {
        return ApiResponse.<TourPriceResponse>builder()
                .result(service.updatePrice(id, request))
                .message("Updated successfully")
                .build();
    }

    @GetMapping
    public ApiResponse<List<TourPriceResponse>> getAll() {
        return ApiResponse.<List<TourPriceResponse>>builder()
                .result(service.getAllPrices())
                .message("Fetched successfully")
                .build();
    }

    @GetMapping("/{id}")
    public ApiResponse<TourPriceResponse> getById(@PathVariable Long id) {
        return ApiResponse.<TourPriceResponse>builder()
                .result(service.getPriceById(id))
                .message("Fetched successfully")
                .build();
    }

    @PostMapping("/batch")
    public ApiResponse<List<TourPriceResponse>> getPricesBatch(@Valid @RequestBody TourPriceBatchRequest request) {
        List<TourPriceResponse> prices = service.getPricesBatch(request.getIds());
        return ApiResponse.<List<TourPriceResponse>>builder()
                .result(prices)
                .message("Fetched successfully")
                .build();
    }
}
