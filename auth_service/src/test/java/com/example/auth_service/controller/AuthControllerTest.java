package com.example.auth_service.controller;

import com.example.auth_service.config.CustomJwtDecoder;
import com.example.auth_service.config.SecurityConfig;
import com.example.auth_service.dto.request.AuthenticationRequest;
import com.example.auth_service.dto.request.LogoutRequest;
import com.example.auth_service.dto.request.RefreshRequest;
import com.example.auth_service.dto.response.AuthenticationResponse;
import com.example.auth_service.dto.response.UserResponse;
import com.example.auth_service.exception.AppException;
import com.example.auth_service.exception.ErrorCode;
import com.example.auth_service.exception.GlobalExceptionHandler;
import com.example.auth_service.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Date;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, com.example.auth_service.config.AuthInternalSecurityProperties.class})
public class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private AuthService authService;

    @MockBean
    private CustomJwtDecoder customJwtDecoder;

    @Test
    void login_whenValidRequest_thenReturnsResponseAndSetsHttpOnlyRefreshCookie() throws Exception {
        AuthenticationRequest authRequest = new AuthenticationRequest();
        authRequest.setEmail("email1@gmail.com");
        authRequest.setPassword("123");

        UserResponse user = new UserResponse();
        user.setId("#1");
        user.setUsername("usr1");
        user.setAvatar("avatar1");
        user.setAddress("address1");
        user.setPhone("phone1");
        user.setEmail("email1@gmail.com");

        AuthenticationResponse authResponse = AuthenticationResponse.builder()
                .token("mock-jwt-token-123")
                .refreshToken("mock-refresh-token-456")
                .expiryTime(new Date())
                .user(user)
                .build();

        when(authService.authenticated(any(AuthenticationRequest.class)))
                .thenReturn(authResponse);

        mockMvc.perform(post("/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(authRequest)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("sgu_refresh_token=mock-refresh-token-456")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/v1/auth/users")))
                .andExpect(jsonPath("$.code", is(1000)))
                .andExpect(jsonPath("$.result.token", is("mock-jwt-token-123")))
                .andExpect(jsonPath("$.result.expiryTime", is(notNullValue())))
                .andExpect(jsonPath("$.result.user.email", is("email1@gmail.com")));
    }

    @Test
    void googleLogin_setsHttpOnlyRefreshCookie() throws Exception {
        AuthenticationResponse authResponse = AuthenticationResponse.builder()
                .token("gg-access-token")
                .refreshToken("gg-refresh-token")
                .expiryTime(new Date())
                .build();
        when(authService.authenticatedWithGG("gg-id-token")).thenReturn(authResponse);

        mockMvc.perform(post("/users/google")
                        .header("Authorization", "gg-id-token"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("sgu_refresh_token=gg-refresh-token")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/v1/auth/users")));
    }

    @Test
    void refresh_prefersCookieOverBodyAndRotatesCookie() throws Exception {
        AuthenticationResponse rotated = AuthenticationResponse.builder()
                .token("new-access-token")
                .refreshToken("new-refresh-token")
                .expiryTime(new Date())
                .build();
        when(authService.refreshToken(any(RefreshRequest.class))).thenReturn(rotated);

        mockMvc.perform(post("/users/refresh")
                        .cookie(new Cookie(AuthController.REFRESH_COOKIE_NAME, "cookie-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("sgu_refresh_token=new-refresh-token")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(jsonPath("$.result.token", is("new-access-token")));

        ArgumentCaptor<RefreshRequest> captor = ArgumentCaptor.forClass(RefreshRequest.class);
        verify(authService).refreshToken(captor.capture());
        assertEquals("cookie-refresh-token", captor.getValue().getToken());
    }

    @Test
    void refresh_fallsBackToBodyWhenCookieAbsent() throws Exception {
        AuthenticationResponse rotated = AuthenticationResponse.builder()
                .token("new-access-token")
                .refreshToken("new-refresh-token")
                .expiryTime(new Date())
                .build();
        when(authService.refreshToken(any(RefreshRequest.class))).thenReturn(rotated);

        mockMvc.perform(post("/users/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(RefreshRequest.builder().token("body-refresh-token").build())))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("sgu_refresh_token=new-refresh-token")));

        ArgumentCaptor<RefreshRequest> captor = ArgumentCaptor.forClass(RefreshRequest.class);
        verify(authService).refreshToken(captor.capture());
        assertEquals("body-refresh-token", captor.getValue().getToken());
    }

    @Test
    void logout_readsCookieAndExpiresRefreshCookie() throws Exception {
        mockMvc.perform(post("/users/logout")
                        .cookie(new Cookie(AuthController.REFRESH_COOKIE_NAME, "cookie-refresh-token"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(LogoutRequest.builder().token("access-token").build())))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("sgu_refresh_token=")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/v1/auth/users")));

        ArgumentCaptor<LogoutRequest> captor = ArgumentCaptor.forClass(LogoutRequest.class);
        verify(authService).logout(captor.capture());
        assertEquals("access-token", captor.getValue().getToken());
        assertEquals("cookie-refresh-token", captor.getValue().getRefreshToken());
    }

    @Test
    void login_whenBodyIsMalformedJson_thenReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(1400)));

        verify(authService, never()).authenticated(any(AuthenticationRequest.class));
    }

    @Test
    void login_whenInvalidCredentials_thenReturnsAppException() throws Exception {
        AuthenticationRequest loginRequest = AuthenticationRequest.builder()
                .email("email1@gmail.com")
                .password("wrongpassword")
                .build();

        ErrorCode unauthorizedError = ErrorCode.UNAUTHENTICATED;

        when(authService.authenticated(any(AuthenticationRequest.class)))
                .thenThrow(new AppException(unauthorizedError));

        mockMvc.perform(post("/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().is(unauthorizedError.getStatusCode().value()))
                .andExpect(jsonPath("$.code", is(unauthorizedError.getCode())))
                .andExpect(jsonPath("$.message", is(unauthorizedError.getMessage())));
    }

    @Test
    void login_whenEmailIsBlank_thenReturnsBadRequest() throws Exception {
        AuthenticationRequest invalidRequest = new AuthenticationRequest();
        invalidRequest.setEmail("");
        invalidRequest.setPassword("password123");

        ErrorCode mailError = ErrorCode.EMAIL_IS_REQUIRED;

        mockMvc.perform(post("/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().is(mailError.getStatusCode().value()))
                .andExpect(jsonPath("$.code", is(mailError.getCode())))
                .andExpect(jsonPath("$.message", is("Vui lòng nhập email")));

        verify(authService, never()).authenticated(any(AuthenticationRequest.class));
    }
}
