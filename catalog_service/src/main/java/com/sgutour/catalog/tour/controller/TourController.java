package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.tour.dto.request.TourRequest;
import com.sgutour.catalog.tour.dto.request.TourSearchRequest;
import com.sgutour.catalog.tour.dto.request.UpdateTourRequest;
import com.sgutour.catalog.tour.dto.response.TourResponse;
import com.sgutour.catalog.tour.service.TourService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/tours")
@RequiredArgsConstructor
public class TourController {

    private final TourService tourService;

    @GetMapping("/{id}")
    public ApiResponse<TourResponse> getTourById(@PathVariable Integer id) {
        return ApiResponse.<TourResponse>builder()
                .result(tourService.getTourById(id))
                .message("Got successfully")
                .build();
    }

    @GetMapping("/list")
    public ApiResponse<List<TourResponse>> getAll() {
        return ApiResponse.<List<TourResponse>>builder()
                .result(tourService.getAllTours())
                .message("Got successfully")
                .build();
    }

    @GetMapping("/random-3")
    public ApiResponse<List<TourResponse>> getRandom3Tours(@RequestParam(required = false) Integer excludeId) {
        return ApiResponse.<List<TourResponse>>builder()
                .result(tourService.getRandom3Tours(excludeId))
                .message("Fetched 3 random tours successfully")
                .build();
    }

    @PostMapping
    public ApiResponse<TourResponse> createTour(@Valid @ModelAttribute TourRequest request) {
        return ApiResponse.<TourResponse>builder()
                .result(tourService.createTour(request))
                .message("Created successfully")
                .build();
    }

    @PutMapping("/{id}")
    public ApiResponse<TourResponse> updateTourAll(@PathVariable int id, @Valid @ModelAttribute UpdateTourRequest request) {
        return ApiResponse.<TourResponse>builder()
                .result(tourService.updateTour(id, request))
                .message("Updated successfully")
                .build();
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_UPDATE')")
    @PostMapping(value = "/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<TourResponse> retryImages(@PathVariable int id,
                                                 @RequestPart("files") List<MultipartFile> files) {
        return ApiResponse.<TourResponse>builder()
                .result(tourService.retryTourImages(id, files))
                .message("Đã cập nhật ảnh tour")
                .build();
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteTour(@PathVariable int id) {
        tourService.deleteTour(id);
        return ApiResponse.<Void>builder()
                .message("Deleted successfully")
                .build();
    }

    @GetMapping("/search")
    public ApiResponse<Page<TourResponse>> searchTours(
            TourSearchRequest request,
            @PageableDefault(page = 0, size = 5) Pageable pageable) {
        return ApiResponse.<Page<TourResponse>>builder()
                .result(tourService.searchTours(request, pageable))
                .message("Search completed successfully")
                .build();
    }
}
