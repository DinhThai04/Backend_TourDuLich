package com.sgutour.catalog.file.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HeaderForwardingTest {
    private HttpServer server;
    private AtomicReference<String> authorization;
    private AtomicReference<String> internalKey;
    private AtomicReference<String> path;
    private AvatarWritePermissionClient client;

    @BeforeEach
    void setup() throws IOException {
        authorization = new AtomicReference<>();
        internalKey = new AtomicReference<>();
        path = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/internal/auth/users", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            internalKey.set(exchange.getRequestHeaders().getFirst("X-Internal-Auth-Key"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        client = new AvatarWritePermissionClient(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/auth",
                "file-to-auth-key",
                Duration.ofSeconds(1),
                Duration.ofSeconds(1));
    }

    @AfterEach
    void teardown() {
        SecurityContextHolder.clearContext();
        if (server != null) server.stop(0);
    }

    @Test
    void forwardsBearerJwtAndInternalAuthHeader() {
        Jwt jwt = Jwt.withTokenValue("caller-jwt-value").header("alg", "HS256").subject("42").build();
        var auth = new TestingAuthenticationToken(jwt, null);
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);

        client.requireWritable("42", false);

        assertEquals("/auth/internal/auth/users/42/avatar-write-permission", path.get());
        assertEquals("Bearer caller-jwt-value", authorization.get());
        assertEquals("file-to-auth-key", internalKey.get());
    }

    @Test
    void rejectsUnauthenticatedCallerBeforeOutboundCall() {
        SecurityContextHolder.clearContext();
        assertThrows(ResponseStatusException.class, () -> client.requireWritable("42", false));
        assertNull(path.get());
    }
}
