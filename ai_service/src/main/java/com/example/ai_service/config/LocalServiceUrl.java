package com.example.ai_service.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Restricts backend clients to loopback and the service names used by Compose. */
public final class LocalServiceUrl {
    private static final Set<String> LOCAL_HOSTS = Set.of(
            "127.0.0.1", "localhost", "api-gateway", "booking-service");

    private LocalServiceUrl() {}

    public static void requireLocal(String baseUrl, String expectedPath, String message) {
        URI uri = parseHttp(baseUrl, message);
        if (!(expectedPath.equals(uri.getPath()) && localHost(uri))
                && !("/booking".equals(expectedPath) && matches(uri, "order-service", 8081, "/booking"))) {
            throw new IllegalStateException(message);
        }
    }

    public static void requireCatalog(String baseUrl) {
        String message = "Invalid local catalog URL.";
        URI uri = parseHttp(baseUrl, message);
        if (!("/api/v1/tour".equals(uri.getPath()) && localHost(uri))
                && !matches(uri, "tour-service", 8086, "/tour")
                && !matches(uri, "catalog-service", 8082, "/tour")) {
            throw new IllegalStateException(message);
        }
    }

    private static URI parseHttp(String baseUrl, String message) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (RuntimeException invalid) {
            throw new IllegalStateException(message, invalid);
        }
        if (!"http".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(message);
        }
        return uri;
    }

    private static boolean localHost(URI uri) {
        return uri.getHost() != null && LOCAL_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    private static boolean matches(URI uri, String host, int port, String path) {
        return host.equals(uri.getHost()) && port == uri.getPort() && path.equals(uri.getPath());
    }
}
