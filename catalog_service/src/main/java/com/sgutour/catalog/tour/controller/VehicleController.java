package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.tour.dto.request.VehicleRequest;
import com.sgutour.catalog.tour.dto.response.VehicleResponse;
import com.sgutour.catalog.tour.service.VehicleService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/vehicles")
@RequiredArgsConstructor
public class VehicleController {
    private final VehicleService vehicleService;

    @PostMapping
    public ApiResponse<VehicleResponse> createVehicle(@Valid @RequestBody VehicleRequest request) {
        return ApiResponse.<VehicleResponse>builder()
                .result(vehicleService.createVehicle(request))
                .message("Created Successfully")
                .build();
    }

    @GetMapping("/list")
    public ApiResponse<List<VehicleResponse>> getAllVehicles() {
        return ApiResponse.<List<VehicleResponse>>builder()
                .result(vehicleService.getAllVehicles())
                .message("Get all vehicles successfully")
                .build();
    }
}
