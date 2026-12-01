package com.sgutour.catalog.file.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.file.config.DownloadThrottle;
import com.sgutour.catalog.file.config.TourGalleryAuthorization;
import com.sgutour.catalog.file.dto.response.FileOwnerResponse;
import com.sgutour.catalog.file.dto.response.FileResponse;
import com.sgutour.catalog.file.dto.response.TourFileResponse;
import com.sgutour.catalog.file.service.FileService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

@RestController
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class FileController {
    TourGalleryAuthorization galleryAuthorization;
    FileService fileService;
    ObjectMapper objectMapper;
    DownloadThrottle downloadThrottle;

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_UPDATE', 'PERM:TOURS_DELETE')")
    @GetMapping("/media/tour-orphans")
    public Page<FileService.DetachedImage> detachedImages(@RequestParam(defaultValue = "0") int page) {
        return fileService.detachedImages(page);
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_DELETE')")
    @DeleteMapping("/media/tour-orphans/{id}")
    public ResponseEntity<Void> deleteDetachedImage(@PathVariable String id) {
        fileService.permanentlyDeleteDetachedImage(id);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_UPDATE')")
    @PostMapping(value = "/media/tour/{tourId}/edit", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<TourFileResponse>> editTourImages(@PathVariable String tourId,
                                                                 @RequestPart("changes") String changes,
                                                                 @RequestPart(value = "files", required = false) List<MultipartFile> files,
                                                                 @RequestHeader(value = "X-Tour-Gallery-Proof", required = false) String proof) throws IOException {
        galleryAuthorization.require("edit", tourId, proof);
        return ResponseEntity.ok(fileService.editTourImages(tourId, removedImages(changes), files));
    }

    private List<String> removedImages(String changes) {
        if (changes.length() > 110000) {
            throw new IllegalArgumentException("Danh sách ảnh quá dài");
        }
        String[] removed;
        try {
            removed = objectMapper.readValue(changes, String[].class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Danh sách ảnh không hợp lệ");
        }
        return removed == null ? List.of() : Arrays.asList(removed);
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:LOCATIONS_CREATE', 'PERM:LOCATIONS_UPDATE')")
    @PostMapping(value = "/media/upload/location", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FileResponse> uploadLocationImg(
            @RequestParam(value = "locationId", required = false) Integer locationId,
            @RequestPart("file") MultipartFile file) throws IOException {
        return ResponseEntity.ok(fileService.uploadFile(file, locationId));
    }

    @GetMapping("/media/download/{fileName}")
    ResponseEntity<Resource> downloadMedia(@PathVariable String fileName,
                                           HttpServletRequest request) throws IOException {
        long retryAfter = downloadThrottle.reserve(request);
        if (retryAfter > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter))
                    .build();
        }
        var fileData = fileService.download(fileName);
        String contentType = fileData.contentType();
        return ResponseEntity.<Resource>ok()
                .header(HttpHeaders.CONTENT_TYPE,
                        contentType == null || contentType.isBlank()
                                ? MediaType.APPLICATION_OCTET_STREAM_VALUE
                                : contentType)
                .body(fileData.resource());
    }

    @GetMapping("/owner/{ownerId}")
    public ResponseEntity<FileOwnerResponse> getFileByOwner(@PathVariable String ownerId) {
        return ResponseEntity.ok(fileService.getFileByOwnerId(ownerId));
    }

    @GetMapping("/media/tours")
    public ResponseEntity<List<TourFileResponse>> getAllMedia(@RequestParam("tourIds") List<String> tourIds) {
        return ResponseEntity.ok(fileService.getTourMedia(tourIds));
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_UPDATE')")
    @PostMapping("/media/uploadTour/{tourId}")
    public ResponseEntity<List<FileResponse>> uploadMultipleFiles(
            @PathVariable("tourId") String tourId,
            @RequestHeader(value = "X-Tour-Gallery-Proof", required = false) String proof,
            @RequestPart("files") List<MultipartFile> files) throws IOException {
        galleryAuthorization.require("retry", tourId, proof);
        return ResponseEntity.ok(fileService.uploadImageTour(tourId, files));
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:TOURS_CREATE')")
    @PostMapping(value = "/media/tour/{tourId}/initial", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<FileResponse>> uploadInitialTourImages(@PathVariable String tourId,
                                                                      @RequestHeader(value = "X-Tour-Gallery-Proof", required = false) String proof,
                                                                      @RequestPart("files") List<MultipartFile> files) throws IOException {
        galleryAuthorization.require("initial", tourId, proof);
        return ResponseEntity.ok(fileService.uploadImageTour(tourId, files));
    }

    @PreAuthorize("hasAnyAuthority('SGU_SUPER_ADMIN', 'PERM:USERS_UPDATE') or #ownerId == authentication.name")
    @PostMapping("/media/uploadAvt/{ownerId}")
    public ResponseEntity<FileResponse> uploadAvt(
            @PathVariable("ownerId") String ownerId,
            @RequestPart("file") MultipartFile file) throws IOException {
        FileResponse response = fileService.uploadAvt(ownerId, file);
        return ResponseEntity.ok(response);
    }
}
