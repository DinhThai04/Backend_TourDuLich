package com.example.auth_service.service;

import com.example.auth_service.dto.internal.InternalTourGuideDtos;
import com.example.auth_service.dto.internal.InternalUserResponse;
import com.example.auth_service.entity.Role;
import com.example.auth_service.entity.TourGuideProfile;
import com.example.auth_service.entity.User;
import com.example.auth_service.entity.UserStatus;
import com.example.auth_service.repository.GuideUnavailabilityRepository;
import com.example.auth_service.repository.TourGuideProfileRepository;
import com.example.auth_service.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class InternalAccountService {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final UserRepository userRepository;
    private final TourGuideProfileRepository guideProfileRepository;
    private final GuideUnavailabilityRepository guideUnavailabilityRepository;

    @Value("${app.registration.customer-role-name:Khách Hàng}")
    private String customerRoleName;

    public record AccountStatus(
            Long id,
            String status,
            boolean tourGuide,
            String availabilityStatus,
            Boolean licenseValid,
            LocalDate licenseExpiry,
            Boolean hasUnavailabilityOverlap
    ) {
        public AccountStatus(Long id, String status, boolean tourGuide) {
            this(id, status, tourGuide, "ACTIVE", true, null, false);
        }
    }

    @Transactional(readOnly = true)
    public Optional<InternalUserResponse> findUser(Long id) {
        return userRepository.findById(id).map(InternalAccountService::toInternalResponse);
    }

    @Transactional(readOnly = true)
    public Optional<AccountStatus> findStatus(Long id) {
        return findStatus(id, null, null);
    }

    @Transactional(readOnly = true)
    public Optional<AccountStatus> findStatus(Long id, LocalDateTime startAt, LocalDateTime endAt) {
        return userRepository.findById(id).map(user -> {
            var role = user.getRole();
            boolean guide = role != null && Boolean.TRUE.equals(role.getActive())
                    && role.getPermissions().stream().anyMatch(permission -> "TOUR_GUIDE_OPERATE".equals(permission.getCode()));
            TourGuideProfile profile = guideProfileRepository.findById(user.getId()).orElse(null);
            String availability = profile != null && profile.getAvailabilityStatus() != null
                    ? profile.getAvailabilityStatus() : "ACTIVE";
            LocalDate licenseExpiry = profile != null ? profile.getLicenseExpiry() : null;
            LocalDate checkDate = endAt != null ? endAt.toLocalDate()
                    : (startAt != null ? startAt.toLocalDate() : LocalDate.now(VN));
            boolean licenseValid = licenseExpiry == null || !licenseExpiry.isBefore(checkDate);
            boolean overlap = startAt != null && endAt != null && startAt.isBefore(endAt)
                    && guideUnavailabilityRepository.existsActiveOverlap(user.getId(), startAt, endAt);
            return new AccountStatus(
                    user.getId(),
                    user.getStatus().name(),
                    guide,
                    availability,
                    licenseValid,
                    licenseExpiry,
                    overlap
            );
        });
    }

    @Transactional(readOnly = true)
    public List<InternalUserResponse> findUsers(List<Long> ids) {
        return userRepository.findAllById(ids.stream().distinct().toList()).stream()
                .map(InternalAccountService::toInternalResponse)
                .toList();
    }

    /** Strictly non-PII batch lookup for tour guides (no email, password, or private fields). */
    @Transactional(readOnly = true)
    public List<InternalTourGuideDtos.BatchItem> findTourGuidesBatch(List<Long> userIds) {
        List<Long> distinctIds = userIds.stream().distinct().toList();
        Map<Long, User> usersById = userRepository.findAllById(distinctIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        Map<Long, TourGuideProfile> profilesById = guideProfileRepository.findByUserIdIn(distinctIds).stream()
                .collect(Collectors.toMap(TourGuideProfile::getUserId, Function.identity()));

        return distinctIds.stream()
                .filter(usersById::containsKey)
                .map(id -> {
                    User u = usersById.get(id);
                    TourGuideProfile p = profilesById.get(id);
                    return new InternalTourGuideDtos.BatchItem(
                            u.getId(),
                            p != null ? p.getGuideCode() : null,
                            p != null && p.getFullName() != null ? p.getFullName() : u.getUsername(),
                            p != null && p.getPublicPhone() != null ? p.getPublicPhone() : u.getPhone(),
                            p != null && p.getAvatarUrl() != null ? p.getAvatarUrl() : u.getAvatar(),
                            p != null && p.getAvailabilityStatus() != null ? p.getAvailabilityStatus() : "ACTIVE",
                            p != null ? p.getLicenseNo() : null,
                            p != null ? p.getLicenseType() : null,
                            p != null ? p.getLicenseExpiry() : null
                    );
                })
                .toList();
    }

    private static InternalUserResponse toInternalResponse(User user) {
        return InternalUserResponse.builder()
                .id(user.getId())
                .email(user.getEmail())
                .phone(user.getPhone())
                .avatar(user.getAvatar())
                .username(user.getUsername())
                .status(user.getStatus().name())
                .role(user.getRole() != null ? user.getRole().getName() : null)
                .build();
    }

    @Transactional
    public HttpStatus avatarWritePermission(Long ownerId, boolean lockTarget, Jwt jwt, Authentication authentication) {
        if (jwt == null) return HttpStatus.UNAUTHORIZED;
        Long actorId;
        try { actorId = Long.parseLong(jwt.getSubject()); }
        catch (NumberFormatException invalid) { return HttpStatus.FORBIDDEN; }

        User actor = userRepository.findWithAccessById(actorId).orElse(null);
        if (actor == null || actor.getStatus() != UserStatus.ACTIVE) {
            return HttpStatus.FORBIDDEN;
        }
        Role actorRole = actor.getRole();
        if (actorRole == null || !Boolean.TRUE.equals(actorRole.getActive())) {
            return HttpStatus.FORBIDDEN;
        }

        User target;
        if (lockTarget) {
            target = userRepository.lockForReview(ownerId).orElse(null);
        } else {
            target = userRepository.findWithAccessById(ownerId).orElse(null);
        }
        if (target == null) return HttpStatus.NOT_FOUND;
        if (target.getStatus() == UserStatus.ARCHIVED) {
            return HttpStatus.CONFLICT;
        }
        if (actorId.equals(ownerId)) return HttpStatus.NO_CONTENT;
        if ("admin".equalsIgnoreCase(actorRole.getName())) return HttpStatus.NO_CONTENT;
        boolean mayUpdate = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "PERM:USERS_UPDATE".equals(a.getAuthority()));
        String customerRole = customerRoleName;
        Role targetRole = target.getRole();
        if (mayUpdate && targetRole != null && customerRole.equalsIgnoreCase(targetRole.getName())) {
            return HttpStatus.NO_CONTENT;
        }
        return HttpStatus.FORBIDDEN;
    }

}
