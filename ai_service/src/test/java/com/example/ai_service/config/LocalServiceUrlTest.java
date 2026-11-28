package com.example.ai_service.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LocalServiceUrlTest {
    @Test
    void consolidatedBookingAddressRequiresTheConfiguredHostPortAndPath() {
        assertDoesNotThrow(() -> booking("http://order-service:8081/booking"));
        assertThrows(IllegalStateException.class, () -> booking("http://order-service:8082/booking"));
        assertThrows(IllegalStateException.class, () -> booking("http://order-service:8081/payment"));
    }

    @Test
    void consolidatedCatalogAddressRequiresTheConfiguredHostPortAndPath() {
        assertDoesNotThrow(() -> LocalServiceUrl.requireCatalog("http://catalog-service:8082/tour"));
        assertThrows(IllegalStateException.class, () -> LocalServiceUrl.requireCatalog("http://catalog-service:8082/search"));
        assertThrows(IllegalStateException.class, () -> LocalServiceUrl.requireCatalog("http://catalog-service:8086/tour"));
    }

    private static void booking(String url) {
        LocalServiceUrl.requireLocal(url, "/booking", "Invalid booking address");
    }
}
