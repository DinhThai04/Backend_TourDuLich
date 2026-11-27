package com.sgutour.catalog.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthenticationErrorEncodingTest {

    @Test
    void writesUtf8VietnameseJsonOnUnauthorized() throws Exception {
        var response = new MockHttpServletResponse();
        new JwtAuthenticationEntryPoint().commence(
                new MockHttpServletRequest(),
                response,
                new BadCredentialsException("invalid"));

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertFalse(body.contains("?"), "Mojibake detected in 401 body: " + body);
        var json = new ObjectMapper().readTree(body);
        assertEquals(1006, json.get("code").asInt());
        assertFalse(json.get("message").asText().isBlank());
    }
}
