package com.example.booking_service.reservation;

import com.example.booking_service.dto.response.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/operations/guides")
public class GuideOperationsController {
    private final GuideOperationsService service;

    public GuideOperationsController(GuideOperationsService service) {
        this.service = service;
    }

    @GetMapping("/schedule")
    public ApiResponse<List<GuideOperationsService.ScheduleItem>> schedule(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.<List<GuideOperationsService.ScheduleItem>>builder()
                .result(service.schedule(from, to)).build();
    }

    @GetMapping("/stats")
    public ApiResponse<List<GuideOperationsService.GuideStatsItem>> stats(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.<List<GuideOperationsService.GuideStatsItem>>builder()
                .result(service.stats(from, to)).build();
    }
}
