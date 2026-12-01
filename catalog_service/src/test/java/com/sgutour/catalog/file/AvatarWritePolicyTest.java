package com.sgutour.catalog.file;

import com.sgutour.catalog.file.config.AvatarWritePermissionClient;
import com.sgutour.catalog.file.service.AvatarWritePolicy;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarWritePolicyTest {
    private HttpServer server;
    private AtomicReference<Integer> status;
    private AtomicReference<String> query;
    private AvatarWritePolicy policy;

    @BeforeEach
    void setup() throws IOException {
        status = new AtomicReference<>(204);
        query = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/internal/auth/users", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        server.start();
        var client = new AvatarWritePermissionClient(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/auth",
                "test-internal-key",
                Duration.ofSeconds(1),
                Duration.ofSeconds(1));
        policy = new AvatarWritePolicy(client);

        Jwt jwt = Jwt.withTokenValue("user-jwt").header("alg", "HS256").subject("42").build();
        var auth = new TestingAuthenticationToken(jwt, null);
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void teardown() {
        SecurityContextHolder.clearContext();
        if (server != null) server.stop(0);
    }

    @Test
    void activeUserIsWritableAndForwardsLockFlag() {
        assertDoesNotThrow(() -> policy.requireWritable("42", true));
        assertTrue("lockTarget=true".equals(query.get()));
    }

    @Test
    void deletedOrUnknownUserMapsHttpStatusAccurately() {
        status.set(404);
        var notFound = assertThrows(ResponseStatusException.class, () -> policy.requireWritable("42", false));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());

        status.set(409);
        var conflict = assertThrows(ResponseStatusException.class, () -> policy.requireWritable("42", false));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        status.set(403);
        var forbidden = assertThrows(ResponseStatusException.class, () -> policy.requireWritable("42", false));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
    }

    @Test
    void authOutageFailsClosedWith503() {
        status.set(503);
        var unavailable = assertThrows(ResponseStatusException.class, () -> policy.requireWritable("42", true));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, unavailable.getStatusCode());
    }
}
