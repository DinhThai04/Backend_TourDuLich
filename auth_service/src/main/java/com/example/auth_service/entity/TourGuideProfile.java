package com.example.auth_service.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "tour_guide_profile")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TourGuideProfile {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "guide_code", nullable = false, unique = true, length = 32)
    private String guideCode;

    @Column(name = "full_name", nullable = false, length = 120)
    private String fullName;

    @Column(name = "license_no", length = 64)
    private String licenseNo;

    @Column(name = "license_type", length = 16)
    private String licenseType;

    @Column(name = "license_expiry")
    private LocalDate licenseExpiry;

    @Column(name = "languages_json", length = 2000)
    private String languagesJson;

    @Column(name = "specialties", length = 500)
    private String specialties;

    @Column(name = "public_phone", length = 30)
    private String publicPhone;

    @Column(name = "avatar_url", length = 500)
    private String avatarUrl;

    @Column(name = "emergency_contact", length = 200)
    private String emergencyContact;

    @Builder.Default
    @Column(name = "availability_status", nullable = false, length = 20)
    private String availabilityStatus = "ACTIVE";

    @Column(name = "notes", length = 1000)
    private String notes;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
