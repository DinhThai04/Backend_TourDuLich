package com.example.auth_service.controller;

import java.time.Duration;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.example.auth_service.dto.request.ApiResponse;
import com.example.auth_service.dto.request.AuthenticationRequest;
import com.example.auth_service.dto.request.ChangePasswordRequest;
import com.example.auth_service.dto.request.IntrospectRequest;
import com.example.auth_service.dto.request.LogoutRequest;
import com.example.auth_service.dto.request.RefreshRequest;
import com.example.auth_service.dto.response.AuthenticationResponse;
import com.example.auth_service.dto.response.IntrospectResponse;
import com.example.auth_service.service.AuthService;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;

@RestController
@RequestMapping("/users")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AuthController {
    public static final String REFRESH_COOKIE_NAME = "sgu_refresh_token";
    public static final String REFRESH_COOKIE_PATH = "/api/v1/auth/users";

    AuthService authService;

    @NonFinal
    @Value("${app.cookie.secure:false}")
    boolean cookieSecure;

    @NonFinal
    @Value("${jwt.refreshable-duration:72000}")
    long refreshableDuration;

    @PostMapping("/login")
    ApiResponse<AuthenticationResponse> login(
            @RequestBody @Valid AuthenticationRequest request,
            HttpServletResponse response) {
        var result = authService.authenticated(request);
        if (result != null && result.getRefreshToken() != null && !result.getRefreshToken().isBlank()) {
            addRefreshCookie(response, result.getRefreshToken(), refreshableDuration);
        }
        return ApiResponse.<AuthenticationResponse>builder()
                .result(result).build();
    }

    @PostMapping("/introspect")
    ApiResponse<IntrospectResponse> authenticate(@RequestBody IntrospectRequest request) {
        var result = authService.introspect(request);
        return ApiResponse.<IntrospectResponse>builder().result(result).build();
    }

    @PostMapping("/refresh")
    ApiResponse<AuthenticationResponse> authenticate(
            @RequestBody(required = false) RefreshRequest request,
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshCookie,
            HttpServletResponse response) {
        String effectiveToken = (refreshCookie != null && !refreshCookie.isBlank())
                ? refreshCookie
                : (request != null ? request.getToken() : null);
        var effectiveRequest = RefreshRequest.builder().token(effectiveToken).build();
        var result = authService.refreshToken(effectiveRequest);
        if (result != null && result.getRefreshToken() != null && !result.getRefreshToken().isBlank()) {
            addRefreshCookie(response, result.getRefreshToken(), refreshableDuration);
        }
        return ApiResponse.<AuthenticationResponse>builder().result(result).build();
    }

    @PostMapping("/logout")
    ApiResponse<Void> logout(
            @RequestBody(required = false) LogoutRequest request,
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshCookie,
            HttpServletResponse response) {
        String accessToken = request != null ? request.getToken() : null;
        String effectiveRefresh = (refreshCookie != null && !refreshCookie.isBlank())
                ? refreshCookie
                : (request != null ? request.getRefreshToken() : null);
        authService.logout(LogoutRequest.builder()
                .token(accessToken)
                .refreshToken(effectiveRefresh)
                .build());
        clearRefreshCookie(response);
        return ApiResponse.<Void>builder().build();
    }

    @PostMapping("/Change-password")
    ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        authService.changePassword(jwt.getSubject(), jwt.getClaimAsString("credentialVersion"), request);
        return ApiResponse.<Void>builder().message("Change password successfully").build();
    }

    @PostMapping("/google")
    ApiResponse<AuthenticationResponse> loginWithGG(
            @RequestHeader("Authorization") String header,
            HttpServletResponse response) throws Exception {
        var result = authService.authenticatedWithGG(header);
        if (result != null && result.getRefreshToken() != null && !result.getRefreshToken().isBlank()) {
            addRefreshCookie(response, result.getRefreshToken(), refreshableDuration);
        }
        return ApiResponse.<AuthenticationResponse>builder()
                .result(result)
                .build();
    }

    private void addRefreshCookie(HttpServletResponse response, String token, long maxAgeSeconds) {
        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE_NAME, token)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(Duration.ofSeconds(maxAgeSeconds))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
