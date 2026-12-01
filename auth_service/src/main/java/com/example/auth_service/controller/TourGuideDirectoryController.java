package com.example.auth_service.controller;

import com.example.auth_service.dto.request.ApiResponse;
import com.example.auth_service.dto.request.TourGuideDtos.*;
import com.example.auth_service.dto.response.TourGuideOption;
import com.example.auth_service.service.TourGuideDirectoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/users/tour-guides")
@RequiredArgsConstructor
public class TourGuideDirectoryController {
    private final TourGuideDirectoryService directory;

    @GetMapping
    @PreAuthorize("@accountAccess.can('GUIDES_READ')")
    public ApiResponse<List<TourGuideOption>> guides(
            @RequestParam(defaultValue = "") String query,
            @RequestParam(required = false) Long selectedId,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime freeFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime freeTo) {
        if (query.length() > 100 || (selectedId != null && selectedId < 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tham số tra cứu không hợp lệ.");
        }
        return ApiResponse.<List<TourGuideOption>>builder()
                .result(directory.find(query, selectedId, language, status, freeFrom, freeTo))
                .build();
    }

    @GetMapping("/me")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<TourGuideOption> getMyProfile(Authentication authentication) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.getSelf(currentUserId(authentication)))
                .build();
    }

    @PutMapping("/me")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<TourGuideOption> updateMyProfile(
            Authentication authentication,
            @RequestBody SelfUpdateGuideRequest request) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.updateSelf(currentUserId(authentication), request))
                .build();
    }

    @GetMapping("/me/unavailability")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<List<UnavailabilityResponse>> listMyUnavailability(Authentication authentication) {
        return ApiResponse.<List<UnavailabilityResponse>>builder()
                .result(directory.listUnavailability(currentUserId(authentication)))
                .build();
    }

    @PostMapping("/me/unavailability")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<UnavailabilityResponse> createMyUnavailability(
            Authentication authentication,
            @RequestBody UnavailabilityRequest request) {
        return ApiResponse.<UnavailabilityResponse>builder()
                .result(directory.createUnavailability(currentUserId(authentication), request))
                .build();
    }

    @PutMapping("/me/unavailability/{id}")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<UnavailabilityResponse> updateMyUnavailability(
            Authentication authentication,
            @PathVariable Long id,
            @RequestBody UnavailabilityRequest request) {
        return ApiResponse.<UnavailabilityResponse>builder()
                .result(directory.updateUnavailability(currentUserId(authentication), id, request))
                .build();
    }

    @DeleteMapping("/me/unavailability/{id}")
    @PreAuthorize("@accountAccess.can('TOUR_GUIDE_OPERATE')")
    public ApiResponse<Void> deleteMyUnavailability(
            Authentication authentication,
            @PathVariable Long id) {
        directory.deleteUnavailability(currentUserId(authentication), id);
        return ApiResponse.<Void>builder().message("Đã xóa lịch bận.").build();
    }

    @GetMapping("/{userId}")
    @PreAuthorize("@accountAccess.can('GUIDES_READ')")
    public ApiResponse<TourGuideOption> getGuide(@PathVariable Long userId) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.getByUserId(userId))
                .build();
    }

    @PostMapping
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<TourGuideOption> createGuide(@RequestBody CreateGuideRequest request) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.createGuide(request))
                .build();
    }

    @PutMapping("/{userId}")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<TourGuideOption> updateGuide(
            @PathVariable Long userId,
            @RequestBody UpdateGuideRequest request) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.updateGuide(userId, request, false))
                .build();
    }

    @PatchMapping("/{userId}")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<TourGuideOption> patchGuide(
            @PathVariable Long userId,
            @RequestBody UpdateGuideRequest request) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.updateGuide(userId, request, true))
                .build();
    }

    @PatchMapping("/{userId}/status")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<TourGuideOption> patchGuideStatus(
            @PathVariable Long userId,
            @RequestBody GuideStatusPatchRequest request) {
        return ApiResponse.<TourGuideOption>builder()
                .result(directory.patchStatus(userId, request))
                .build();
    }

    @GetMapping("/{userId}/unavailability")
    @PreAuthorize("@accountAccess.can('GUIDES_READ')")
    public ApiResponse<List<UnavailabilityResponse>> listGuideUnavailability(@PathVariable Long userId) {
        return ApiResponse.<List<UnavailabilityResponse>>builder()
                .result(directory.listUnavailability(userId))
                .build();
    }

    @PostMapping("/{userId}/unavailability")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<UnavailabilityResponse> createGuideUnavailability(
            @PathVariable Long userId,
            @RequestBody UnavailabilityRequest request) {
        return ApiResponse.<UnavailabilityResponse>builder()
                .result(directory.createUnavailability(userId, request))
                .build();
    }

    @PutMapping("/{userId}/unavailability/{id}")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<UnavailabilityResponse> updateGuideUnavailability(
            @PathVariable Long userId,
            @PathVariable Long id,
            @RequestBody UnavailabilityRequest request) {
        return ApiResponse.<UnavailabilityResponse>builder()
                .result(directory.updateUnavailability(userId, id, request))
                .build();
    }

    @DeleteMapping("/{userId}/unavailability/{id}")
    @PreAuthorize("@accountAccess.can('GUIDES_MANAGE')")
    public ApiResponse<Void> deleteGuideUnavailability(
            @PathVariable Long userId,
            @PathVariable Long id) {
        directory.deleteUnavailability(userId, id);
        return ApiResponse.<Void>builder().message("Đã xóa lịch bận.").build();
    }

    private static Long currentUserId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Vui lòng đăng nhập.");
        }
        try {
            return Long.parseLong(authentication.getName());
        } catch (NumberFormatException invalid) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Phiên đăng nhập không hợp lệ.");
        }
    }
}
