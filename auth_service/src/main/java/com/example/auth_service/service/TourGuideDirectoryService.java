package com.example.auth_service.service;

import com.example.auth_service.dto.request.TourGuideDtos.*;
import com.example.auth_service.dto.response.TourGuideOption;
import com.example.auth_service.entity.GuideUnavailability;
import com.example.auth_service.entity.Role;
import com.example.auth_service.entity.TourGuideProfile;
import com.example.auth_service.entity.User;
import com.example.auth_service.entity.UserStatus;
import com.example.auth_service.repository.GuideUnavailabilityRepository;
import com.example.auth_service.repository.RoleRepository;
import com.example.auth_service.repository.TourGuideProfileRepository;
import com.example.auth_service.repository.UserRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TourGuideDirectoryService {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Set<String> VALID_LICENSE_TYPES = Set.of("NOI_DIA", "QUOC_TE");
    private static final Set<String> VALID_AVAILABILITY = Set.of("ACTIVE", "ON_LEAVE", "INACTIVE");
    private static final Set<String> VALID_UNAVAIL_STATUS = Set.of("PENDING", "APPROVED", "CANCELLED");

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final TourGuideProfileRepository profileRepository;
    private final GuideUnavailabilityRepository unavailabilityRepository;
    private final PasswordEncoder passwordEncoder;
    private final SessionEpochService sessionEpochService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<TourGuideOption> find(String query, Long selectedId) {
        return find(query, selectedId, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<TourGuideOption> find(
            String query,
            Long selectedId,
            String language,
            String status,
            LocalDateTime freeFrom,
            LocalDateTime freeTo) {
        String q = query == null ? "" : query.strip();
        String search = "%" + q.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        String normalizedStatus = normalizeOptionalStatus(status);
        String normalizedLang = language == null || language.isBlank() ? null : language.strip().toLowerCase(Locale.ROOT);
        if ((freeFrom != null) != (freeTo != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần cung cấp cả freeFrom và freeTo khi lọc theo khoảng thời gian rảnh.");
        }
        if (freeFrom != null && !freeFrom.isBefore(freeTo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "freeFrom phải trước freeTo.");
        }

        StringBuilder sql = new StringBuilder("""
                SELECT u.id, u.username, u.email, u.status AS account_status, u.phone, u.avatar,
                       p.guide_code, p.full_name, p.license_no, p.license_type, p.license_expiry,
                       p.languages_json, p.specialties, p.public_phone, p.avatar_url,
                       p.emergency_contact, p.availability_status, p.notes, p.updated_at
                FROM users u
                JOIN roles r ON r.id = u.role_id
                INNER JOIN tour_guide_profile p ON p.user_id = u.id
                WHERE (
                    (? IS NOT NULL AND u.id = ?)
                    OR (
                        r.active = 1
                        AND EXISTS (
                            SELECT 1 FROM permission_role pr JOIN permissions perm ON perm.id = pr.permission_id
                            WHERE pr.role_id = r.id AND perm.code = 'TOUR_GUIDE_OPERATE'
                        )
                        AND (
                            u.username LIKE ? ESCAPE '!'
                            OR u.email LIKE ? ESCAPE '!'
                            OR COALESCE(p.full_name, '') LIKE ? ESCAPE '!'
                            OR COALESCE(p.guide_code, '') LIKE ? ESCAPE '!'
                        )
                """);
        List<Object> params = new ArrayList<>();
        params.add(selectedId);
        params.add(selectedId);
        params.add(search);
        params.add(search);
        params.add(search);
        params.add(search);

        if (normalizedStatus != null) {
            sql.append(" AND COALESCE(p.availability_status, 'ACTIVE') = ? ");
            params.add(normalizedStatus);
        } else {
            sql.append(" AND u.status = 'ACTIVE' ");
        }

        if (freeFrom != null) {
            sql.append("""
                    AND NOT EXISTS (
                        SELECT 1 FROM guide_unavailability gu
                        WHERE gu.user_id = u.id
                          AND gu.status <> 'CANCELLED'
                          AND gu.start_at < ?
                          AND gu.end_at > ?
                    )
                    """);
            params.add(Timestamp.valueOf(freeTo));
            params.add(Timestamp.valueOf(freeFrom));
        }

        sql.append("""
                    )
                )
                ORDER BY CASE WHEN ? IS NOT NULL AND u.id = ? THEN 0 ELSE 1 END, u.username, u.id
                LIMIT 100
                """);
        params.add(selectedId);
        params.add(selectedId);

        List<TourGuideOption> rows = jdbc.query(sql.toString(), (rs, index) -> {
            Date expiry = rs.getDate("license_expiry");
            Timestamp updated = rs.getTimestamp("updated_at");
            String username = rs.getString("username");
            String fullName = rs.getString("full_name");
            String publicPhone = rs.getString("public_phone");
            String avatarUrl = rs.getString("avatar_url");
            String avail = rs.getString("availability_status");
            return new TourGuideOption(
                    rs.getLong("id"),
                    username,
                    rs.getString("email"),
                    rs.getString("guide_code"),
                    fullName != null && !fullName.isBlank() ? fullName : username,
                    rs.getString("license_no"),
                    rs.getString("license_type"),
                    expiry == null ? null : expiry.toLocalDate(),
                    parseLanguages(rs.getString("languages_json")),
                    rs.getString("specialties"),
                    publicPhone != null ? publicPhone : rs.getString("phone"),
                    avatarUrl != null ? avatarUrl : rs.getString("avatar"),
                    rs.getString("emergency_contact"),
                    avail != null ? avail : "ACTIVE",
                    rs.getString("notes"),
                    rs.getString("account_status"),
                    updated == null ? null : updated.toLocalDateTime()
            );
        }, params.toArray());

        if (normalizedLang != null) {
            rows = rows.stream()
                    .filter(g -> (selectedId != null && g.id() == selectedId)
                            || g.languages().stream().anyMatch(l -> l != null && l.toLowerCase(Locale.ROOT).equals(normalizedLang)))
                    .toList();
        }
        return rows.size() > 30 && normalizedStatus == null && normalizedLang == null && freeFrom == null
                ? rows.subList(0, 30)
                : rows;
    }

    @Transactional(readOnly = true)
    public TourGuideOption getByUserId(Long userId) {
        User user = userRepository.findWithAccessById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hướng dẫn viên."));
        TourGuideProfile profile = profileRepository.findById(userId).orElse(null);
        return toOption(user, profile);
    }

    @Transactional
    public TourGuideOption createGuide(CreateGuideRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thiếu thông tin hướng dẫn viên.");
        }
        String username = requireText(req.username(), "Tên đăng nhập không được để trống.", 50);
        String email = requireText(req.email(), "Email không được để trống.", 255).toLowerCase(Locale.ROOT);
        String password = req.password();
        if (password == null || password.isBlank() || password.length() < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Mật khẩu ban đầu cần ít nhất 8 ký tự và tối đa 72 byte UTF-8.");
        }
        String fullName = req.fullName() != null && !req.fullName().isBlank()
                ? req.fullName().strip() : username;
        if (fullName.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Họ tên tối đa 120 ký tự.");
        }
        String licenseType = normalizeLicenseType(req.licenseType());
        String availability = req.availabilityStatus() == null || req.availabilityStatus().isBlank()
                ? "ACTIVE" : requireAvailability(req.availabilityStatus());

        if (userRepository.existsByEmail(email) || userRepository.existsByUsername(username)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email hoặc tên đăng nhập đã được sử dụng.");
        }
        String requestedCode = req.guideCode() == null || req.guideCode().isBlank() ? null : req.guideCode().strip();
        if (requestedCode != null && profileRepository.existsByGuideCodeIgnoreCase(requestedCode)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã hướng dẫn viên đã tồn tại.");
        }

        Role guideRole = findTourGuideRole();
        User user = User.builder()
                .username(username)
                .email(email)
                .password(passwordEncoder.encode(password))
                .phone(trimToNull(req.publicPhone(), 30))
                .avatar(trimToNull(req.avatarUrl(), 500))
                .role(guideRole)
                .status(UserStatus.ACTIVE)
                .provider("LOCAL")
                .mustChangePassword(true)
                .build();
        user = userRepository.saveAndFlush(user);

        String guideCode = requestedCode != null ? requestedCode : generateGuideCode(user.getId());
        TourGuideProfile profile = TourGuideProfile.builder()
                .userId(user.getId())
                .guideCode(guideCode)
                .fullName(fullName)
                .licenseNo(trimToNull(req.licenseNo(), 64))
                .licenseType(licenseType)
                .licenseExpiry(req.licenseExpiry())
                .languagesJson(writeLanguages(req.languages()))
                .specialties(trimToNull(req.specialties(), 500))
                .publicPhone(trimToNull(req.publicPhone(), 30))
                .avatarUrl(trimToNull(req.avatarUrl(), 500))
                .emergencyContact(trimToNull(req.emergencyContact(), 200))
                .availabilityStatus(availability)
                .notes(trimToNull(req.notes(), 1000))
                .updatedAt(LocalDateTime.now(VN))
                .build();
        profile = profileRepository.saveAndFlush(profile);
        return toOption(user, profile);
    }

    @Transactional
    public TourGuideOption updateGuide(Long userId, UpdateGuideRequest req, boolean partial) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thiếu dữ liệu cập nhật.");
        }
        User user = userRepository.lockForLifecycle(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hướng dẫn viên."));
        TourGuideProfile profile = profileRepository.findById(userId)
                .orElseGet(() -> TourGuideProfile.builder()
                        .userId(userId)
                        .guideCode(generateGuideCode(userId))
                        .fullName(user.getUsername())
                        .availabilityStatus("ACTIVE")
                        .updatedAt(LocalDateTime.now(VN))
                        .build());

        String previousAvailability = profile.getAvailabilityStatus();
        if (!partial || req.guideCode() != null) {
            String code = trimToNull(req.guideCode(), 32);
            if (code != null) {
                if (profileRepository.existsByGuideCodeIgnoreCaseAndUserIdNot(code, userId)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã hướng dẫn viên đã tồn tại.");
                }
                profile.setGuideCode(code);
            }
        }
        if (!partial || req.fullName() != null) {
            String fullName = trimToNull(req.fullName(), 120);
            if (fullName != null) profile.setFullName(fullName);
        }
        if (!partial || req.licenseNo() != null) {
            profile.setLicenseNo(trimToNull(req.licenseNo(), 64));
        }
        if (!partial || req.licenseType() != null) {
            profile.setLicenseType(normalizeLicenseType(req.licenseType()));
        }
        if (!partial || req.licenseExpiry() != null) {
            profile.setLicenseExpiry(req.licenseExpiry());
        }
        if (!partial || req.languages() != null) {
            profile.setLanguagesJson(writeLanguages(req.languages()));
        }
        if (!partial || req.specialties() != null) {
            profile.setSpecialties(trimToNull(req.specialties(), 500));
        }
        if (!partial || req.publicPhone() != null) {
            profile.setPublicPhone(trimToNull(req.publicPhone(), 30));
        }
        if (!partial || req.avatarUrl() != null) {
            profile.setAvatarUrl(trimToNull(req.avatarUrl(), 500));
        }
        if (!partial || req.emergencyContact() != null) {
            profile.setEmergencyContact(trimToNull(req.emergencyContact(), 200));
        }
        if (!partial || req.availabilityStatus() != null) {
            if (req.availabilityStatus() != null && !req.availabilityStatus().isBlank()) {
                profile.setAvailabilityStatus(requireAvailability(req.availabilityStatus()));
            }
        }
        if (!partial || req.notes() != null) {
            profile.setNotes(trimToNull(req.notes(), 1000));
        }
        profile.setUpdatedAt(LocalDateTime.now(VN));
        profile = profileRepository.saveAndFlush(profile);

        if (!profile.getAvailabilityStatus().equals(previousAvailability)
                && ("INACTIVE".equals(profile.getAvailabilityStatus()) || "ON_LEAVE".equals(profile.getAvailabilityStatus()))) {
            sessionEpochService.revokeAll(List.of(userId),
                    "Trạng thái hướng dẫn viên chuyển sang " + profile.getAvailabilityStatus() + ", đã thu hồi phiên đăng nhập");
        }
        return toOption(user, profile);
    }

    @Transactional
    public TourGuideOption patchStatus(Long userId, GuideStatusPatchRequest req) {
        if (req == null || (req.availabilityStatus() == null && req.lockAccount() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần cung cấp trạng thái mới.");
        }
        User user = userRepository.lockForLifecycle(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hướng dẫn viên."));
        TourGuideProfile profile = profileRepository.findById(userId)
                .orElseGet(() -> TourGuideProfile.builder()
                        .userId(userId)
                        .guideCode(generateGuideCode(userId))
                        .fullName(user.getUsername())
                        .availabilityStatus("ACTIVE")
                        .updatedAt(LocalDateTime.now(VN))
                        .build());

        boolean shouldRevoke = false;
        if (req.availabilityStatus() != null && !req.availabilityStatus().isBlank()) {
            String nextAvail = requireAvailability(req.availabilityStatus());
            profile.setAvailabilityStatus(nextAvail);
            if ("INACTIVE".equals(nextAvail) || "ON_LEAVE".equals(nextAvail)) {
                shouldRevoke = true;
            }
        }
        if (Boolean.TRUE.equals(req.lockAccount())) {
            user.setStatus(UserStatus.LOCKED);
            userRepository.saveAndFlush(user);
            shouldRevoke = true;
        } else if (Boolean.FALSE.equals(req.lockAccount()) && user.getStatus() == UserStatus.LOCKED) {
            user.setStatus(UserStatus.ACTIVE);
            userRepository.saveAndFlush(user);
        }
        profile.setUpdatedAt(LocalDateTime.now(VN));
        profile = profileRepository.saveAndFlush(profile);

        if (shouldRevoke) {
            String reason = req.reason() != null && !req.reason().isBlank()
                    ? req.reason().strip()
                    : "Cập nhật trạng thái hướng dẫn viên (" + profile.getAvailabilityStatus() + "), đã thu hồi phiên đăng nhập";
            sessionEpochService.revokeAll(List.of(userId), reason);
        }
        return toOption(user, profile);
    }

    @Transactional(readOnly = true)
    public TourGuideOption getSelf(Long userId) {
        return getByUserId(userId);
    }

    /** Guide self-update: strictly limited to publicPhone, avatarUrl, and languages. */
    @Transactional
    public TourGuideOption updateSelf(Long userId, SelfUpdateGuideRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thiếu dữ liệu cập nhật.");
        }
        User user = userRepository.findWithAccessById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản."));
        TourGuideProfile profile = profileRepository.findById(userId)
                .orElseGet(() -> TourGuideProfile.builder()
                        .userId(userId)
                        .guideCode(generateGuideCode(userId))
                        .fullName(user.getUsername())
                        .availabilityStatus("ACTIVE")
                        .updatedAt(LocalDateTime.now(VN))
                        .build());
        if (req.publicPhone() != null) {
            profile.setPublicPhone(trimToNull(req.publicPhone(), 30));
        }
        if (req.avatarUrl() != null) {
            profile.setAvatarUrl(trimToNull(req.avatarUrl(), 500));
        }
        if (req.languages() != null) {
            profile.setLanguagesJson(writeLanguages(req.languages()));
        }
        profile.setUpdatedAt(LocalDateTime.now(VN));
        profile = profileRepository.saveAndFlush(profile);
        return toOption(user, profile);
    }

    @Transactional(readOnly = true)
    public List<UnavailabilityResponse> listUnavailability(Long userId) {
        if (!userRepository.existsById(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hướng dẫn viên.");
        }
        return unavailabilityRepository.findByUserIdOrderByStartAtDesc(userId).stream()
                .map(TourGuideDirectoryService::toUnavailabilityResponse)
                .toList();
    }

    @Transactional
    public UnavailabilityResponse createUnavailability(Long userId, UnavailabilityRequest req) {
        if (!userRepository.existsById(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hướng dẫn viên.");
        }
        validateUnavailabilityWindow(req);
        String status = req.status() == null || req.status().isBlank()
                ? "APPROVED" : requireUnavailStatus(req.status());
        GuideUnavailability saved = unavailabilityRepository.saveAndFlush(GuideUnavailability.builder()
                .userId(userId)
                .startAt(req.startAt())
                .endAt(req.endAt())
                .reason(trimToNull(req.reason(), 500))
                .status(status)
                .build());
        return toUnavailabilityResponse(saved);
    }

    @Transactional
    public UnavailabilityResponse updateUnavailability(Long userId, Long id, UnavailabilityRequest req) {
        validateUnavailabilityWindow(req);
        GuideUnavailability existing = unavailabilityRepository.findById(id)
                .filter(item -> item.getUserId().equals(userId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch bận."));
        existing.setStartAt(req.startAt());
        existing.setEndAt(req.endAt());
        existing.setReason(trimToNull(req.reason(), 500));
        if (req.status() != null && !req.status().isBlank()) {
            existing.setStatus(requireUnavailStatus(req.status()));
        }
        return toUnavailabilityResponse(unavailabilityRepository.saveAndFlush(existing));
    }

    @Transactional
    public void deleteUnavailability(Long userId, Long id) {
        GuideUnavailability existing = unavailabilityRepository.findById(id)
                .filter(item -> item.getUserId().equals(userId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy lịch bận."));
        unavailabilityRepository.delete(existing);
    }

    private Role findTourGuideRole() {
        Role role = roleRepository.findByNameIgnoreCase("Hướng dẫn viên")
                .or(() -> roleRepository.findByNameIgnoreCase("tour_guide"))
                .orElse(null);
        if (role == null || !Boolean.TRUE.equals(role.getActive())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Chưa cấu hình vai trò 'Hướng dẫn viên' đang hoạt động.");
        }
        return role;
    }

    private String generateGuideCode(Long userId) {
        String base = String.format("HDV-%04d", userId);
        if (!profileRepository.existsByGuideCodeIgnoreCase(base)) {
            return base;
        }
        return base + "-" + (System.currentTimeMillis() % 10000);
    }

    private TourGuideOption toOption(User user, TourGuideProfile p) {
        return new TourGuideOption(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                p != null ? p.getGuideCode() : null,
                p != null && p.getFullName() != null ? p.getFullName() : user.getUsername(),
                p != null ? p.getLicenseNo() : null,
                p != null ? p.getLicenseType() : null,
                p != null ? p.getLicenseExpiry() : null,
                p != null ? parseLanguages(p.getLanguagesJson()) : List.of(),
                p != null ? p.getSpecialties() : null,
                p != null && p.getPublicPhone() != null ? p.getPublicPhone() : user.getPhone(),
                p != null && p.getAvatarUrl() != null ? p.getAvatarUrl() : user.getAvatar(),
                p != null ? p.getEmergencyContact() : null,
                p != null && p.getAvailabilityStatus() != null ? p.getAvailabilityStatus() : "ACTIVE",
                p != null ? p.getNotes() : null,
                user.getStatus() != null ? user.getStatus().name() : "ACTIVE",
                p != null ? p.getUpdatedAt() : null
        );
    }

    private static UnavailabilityResponse toUnavailabilityResponse(GuideUnavailability g) {
        return new UnavailabilityResponse(g.getId(), g.getUserId(), g.getStartAt(), g.getEndAt(), g.getReason(), g.getStatus());
    }

    private List<String> parseLanguages(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<String> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            return parsed == null ? List.of() : parsed.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private String writeLanguages(List<String> languages) {
        if (languages == null) return null;
        List<String> cleaned = languages.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::strip)
                .distinct()
                .toList();
        try {
            return objectMapper.writeValueAsString(cleaned);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Danh sách ngôn ngữ không hợp lệ.");
        }
    }

    private static void validateUnavailabilityWindow(UnavailabilityRequest req) {
        if (req == null || req.startAt() == null || req.endAt() == null || !req.startAt().isBefore(req.endAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Thời gian bắt đầu phải trước thời gian kết thúc.");
        }
    }

    private static String normalizeLicenseType(String value) {
        if (value == null || value.isBlank()) return null;
        String upper = value.strip().toUpperCase(Locale.ROOT);
        if (!VALID_LICENSE_TYPES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Hạng thẻ phải là NOI_DIA hoặc QUOC_TE.");
        }
        return upper;
    }

    private static String normalizeOptionalStatus(String value) {
        if (value == null || value.isBlank()) return null;
        return requireAvailability(value);
    }

    private static String requireAvailability(String value) {
        String upper = value.strip().toUpperCase(Locale.ROOT);
        if (!VALID_AVAILABILITY.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái sẵn sàng phải là ACTIVE, ON_LEAVE hoặc INACTIVE.");
        }
        return upper;
    }

    private static String requireUnavailStatus(String value) {
        String upper = value.strip().toUpperCase(Locale.ROOT);
        if (!VALID_UNAVAIL_STATUS.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái lịch bận phải là PENDING, APPROVED hoặc CANCELLED.");
        }
        return upper;
    }

    private static String requireText(String value, String message, int maxLen) {
        if (value == null || value.isBlank() || value.strip().length() > maxLen) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
        return value.strip();
    }

    private static String trimToNull(String value, int maxLen) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.strip();
        if (trimmed.length() > maxLen) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Giá trị vượt quá độ dài tối đa " + maxLen + " ký tự.");
        }
        return trimmed;
    }
}
