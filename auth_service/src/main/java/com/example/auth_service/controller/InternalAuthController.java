package com.example.auth_service.controller;

import com.example.auth_service.dto.internal.InternalTourGuideDtos;
import com.example.auth_service.dto.internal.InternalUserResponse;
import com.example.auth_service.service.InternalAccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@RestController
@RequestMapping("/internal/auth")
@RequiredArgsConstructor
public class InternalAuthController {
    private final InternalAccountService accounts;

    @GetMapping("/users/{id}")
    public ResponseEntity<InternalUserResponse> getUserById(@PathVariable Long id) {
        return ResponseEntity.of(accounts.findUser(id));
    }

    @GetMapping("/users/{id}/status")
    public ResponseEntity<InternalAccountService.AccountStatus> getUserStatus(
            @PathVariable Long id,
            @RequestParam(required = false) String startAt,
            @RequestParam(required = false) String endAt) {
        LocalDateTime parsedStart;
        LocalDateTime parsedEnd;
        try {
            parsedStart = parseTimestamp(startAt, false);
            parsedEnd = parseTimestamp(endAt, true);
        } catch (DateTimeParseException invalid) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.of(accounts.findStatus(id, parsedStart, parsedEnd));
    }

    @PostMapping("/users/batch")
    public ResponseEntity<List<InternalUserResponse>> getUsersBatch(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1)) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(accounts.findUsers(ids));
    }

    @PostMapping("/tour-guides/batch")
    public ResponseEntity<List<InternalTourGuideDtos.BatchItem>> getTourGuidesBatch(
            @RequestBody InternalTourGuideDtos.BatchRequest request) {
        List<Long> ids = request == null ? null : request.userIds();
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1)) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(accounts.findTourGuidesBatch(ids));
    }

    @PostMapping("/users/{ownerId}/avatar-write-permission")
    public ResponseEntity<Void> checkAvatarWritePermission(
            @PathVariable Long ownerId,
            @RequestParam(defaultValue = "false") boolean lockTarget,
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication) {
        return ResponseEntity.status(accounts.avatarWritePermission(ownerId, lockTarget, jwt, authentication)).build();
    }

    private static LocalDateTime parseTimestamp(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.strip();
        try {
            return LocalDateTime.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            LocalDate date = LocalDate.parse(trimmed);
            return endOfDay ? date.atTime(LocalTime.MAX) : date.atStartOfDay();
        }
    }
}
