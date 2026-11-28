package com.example.auth_service.dto.internal;

import java.time.LocalDate;
import java.util.List;

public final class InternalTourGuideDtos {
    private InternalTourGuideDtos() {}

    public record BatchRequest(List<Long> userIds) {}

    /** Strict non-PII batch item: zero email/password/sensitive fields. */
    public record BatchItem(
            Long userId,
            String guideCode,
            String fullName,
            String publicPhone,
            String avatarUrl,
            String availabilityStatus,
            String licenseNo,
            String licenseType,
            LocalDate licenseExpiry
    ) {}
}
