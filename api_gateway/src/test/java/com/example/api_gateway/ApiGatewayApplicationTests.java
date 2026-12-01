package com.example.api_gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"MAIL_INTERNAL_API_KEY=test-mail-key"})
class ApiGatewayApplicationTests {

    @Autowired RouteLocator routes;

    @Test void rewritesConfirmationToBookingOwner() {
        var route = routes.getRoutes().filter(candidate -> candidate.getId().equals("confirm-departure")).blockFirst();
        assertNotNull(route);
        assertEquals("http://order-service:8081", route.getUri().toString());
        var request = MockServerHttpRequest.post("/api/v1/tour/departures/42/confirm-departure").build();
        var exchange = MockServerWebExchange.from(request);
        assertEquals(Boolean.TRUE, Mono.from(route.getPredicate().apply(exchange)).block());
        route.getFilters().getFirst().filter(exchange, forwarded -> {
            assertEquals("/booking/operations/departures/42/confirm-departure", forwarded.getRequest().getPath().value());
            return Mono.empty();
        }).block();
    }

    @Test void routesMapToFiveConsolidatedServices() {
        var byId = routes.getRoutes().collectMap(route -> route.getId(), route -> route.getUri().toString()).block();
        assertNotNull(byId);
        assertEquals("http://auth-service:8080", byId.get("auth-service"));
        assertEquals("http://catalog-service:8082", byId.get("tour-service"));
        assertEquals("http://catalog-service:8082", byId.get("pricing-service"));
        assertEquals("http://catalog-service:8082", byId.get("file-service"));
        assertEquals("http://catalog-service:8082", byId.get("search-service"));
        assertEquals("http://order-service:8081", byId.get("booking-service"));
        assertEquals("http://order-service:8081", byId.get("payment-service"));
        assertEquals("http://order-service:8081", byId.get("invoice-service"));
        assertEquals("http://order-service:8081", byId.get("admin-audit-logs"));
        assertEquals("http://order-service:8081", byId.get("operations-service"));
        assertEquals("http://order-service:8081", byId.get("confirm-departure"));
        assertEquals("http://ai-service:8091", byId.get("ai-service"));
        assertEquals("http://ai-service:8091", byId.get("ai_policies"));
        assertEquals("http://ai-service:8091", byId.get("ai_booking_help"));
    }

    @Test void rewritesOperationsRoutesToOrderServiceBookingPrefix() {
        var route = routes.getRoutes().filter(candidate -> candidate.getId().equals("operations-service")).blockFirst();
        assertNotNull(route);
        assertEquals("http://order-service:8081", route.getUri().toString());
        for (String path : new String[]{
                "/api/v1/operations/departures/assigned/summary",
                "/api/v1/operations/departures/42/manifest/guide/acknowledge",
                "/api/v1/operations/departures/42/manifest/guide/decline",
                "/api/v1/operations/guides/schedule",
                "/api/v1/operations/guides/stats",
                "/api/v1/operations/departures/42/manifest/incidents",
                "/api/v1/operations/departures/42/manifest/qr-resolve",
                "/api/v1/operations/departures/42/manifest/passengers/batch",
                "/api/v1/operations/departures/42/manifest/export"
        }) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            assertEquals(Boolean.TRUE, Mono.from(route.getPredicate().apply(exchange)).block(), "Should match " + path);
            var afterStrip = new java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange>();
            route.getFilters().get(0).filter(exchange, ex -> {
                afterStrip.set(ex);
                return Mono.empty();
            }).block();
            route.getFilters().get(1).filter(afterStrip.get(), forwarded -> {
                String expected = "/booking" + path.substring("/api/v1".length());
                assertEquals(expected, forwarded.getRequest().getPath().value());
                return Mono.empty();
            }).block();
        }
    }

    @Test void routesBookingNotificationsAndTicketTokenToOrderService() {
        var route = routes.getRoutes().filter(candidate -> candidate.getId().equals("booking-service")).blockFirst();
        assertNotNull(route);
        assertEquals("http://order-service:8081", route.getUri().toString());
        for (String path : new String[]{
                "/api/v1/booking/notifications",
                "/api/v1/booking/notifications/unread-count",
                "/api/v1/booking/notifications/9/read",
                "/api/v1/booking/notifications/read-all",
                "/api/v1/booking/bookings/15/ticket-token"
        }) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            assertEquals(Boolean.TRUE, Mono.from(route.getPredicate().apply(exchange)).block(), "Should match " + path);
            route.getFilters().getFirst().filter(exchange, forwarded -> {
                assertEquals(path.substring("/api/v1".length()), forwarded.getRequest().getPath().value());
                return Mono.empty();
            }).block();
        }
    }

	@Test
	void contextLoads() {
	}

}
