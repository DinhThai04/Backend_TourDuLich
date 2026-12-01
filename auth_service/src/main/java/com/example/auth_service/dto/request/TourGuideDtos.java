package com.example.auth_service.dto.request;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class TourGuideDtos {
    private TourGuideDtos() {}

    public record CreateGuideRequest(
            String username,
            String email,
            String password,
            String guideCode,
            String fullName,
            String licenseNo,
            String licenseType,
            LocalDate licenseExpiry,
            List<String> languages,
            String specialties,
            String publicPhone,
            String avatarUrl,
            String emergencyContact,
            String availabilityStatus,
            String notes
    ) {}

    public record UpdateGuideRequest(
            String guideCode,
            String fullName,
            String licenseNo,
            String licenseType,
            LocalDate licenseExpiry,
            List<String> languages,
            String specialties,
            String publicPhone,
            String avatarUrl,
            String emergencyContact,
            String availabilityStatus,
            String notes
    ) {}

    /** Self-service guide update: ONLY publicPhone, avatarUrl, and languages are writable. */
    public record SelfUpdateGuideRequest(
            String publicPhone,
            String avatarUrl,
            List<String> languages
    ) {}

    public record GuideStatusPatchRequest(
            String availabilityStatus,
            Boolean lockAccount,
            String reason
    ) {}

    public record UnavailabilityRequest(
            LocalDateTime startAt,
            LocalDateTime endAt,
            String reason,
            String status
    ) {}

    public record UnavailabilityResponse(
            Long id,
            Long userId,
            LocalDateTime startAt,
            LocalDateTime endAt,
            String reason,
            String status
    ) {}
}
