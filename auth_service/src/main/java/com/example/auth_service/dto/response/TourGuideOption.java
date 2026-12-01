package com.example.auth_service.dto.response;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record TourGuideOption(
        long id,
        String name,
        String email,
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
        String notes,
        String accountStatus,
        LocalDateTime updatedAt
) {
    /** Backwards-compatible 3-arg constructor for legacy callers/tests. */
    public TourGuideOption(long id, String name, String email) {
        this(id, name, email, null, name, null, null, null, List.of(), null, null, null, null, "ACTIVE", null, "ACTIVE", null);
    }
}
