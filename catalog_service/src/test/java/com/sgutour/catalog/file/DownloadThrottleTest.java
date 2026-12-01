package com.sgutour.catalog.file;

import com.sgutour.catalog.file.config.DownloadThrottle;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadThrottleTest {

    @Test
    void enforcesPerClientMinuteBudgetAndReturnsRetryAfterSeconds() {
        var throttle = new DownloadThrottle(2);
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("198.51.100.10");

        assertEquals(0L, throttle.reserve(req));
        assertEquals(0L, throttle.reserve(req));
        long retryAfter = throttle.reserve(req);
        assertTrue(retryAfter >= 1L && retryAfter <= 60L);
    }

    @Test
    void usesForwardedIpOnlyWhenRemoteIsTrustedProxy() {
        var throttle = new DownloadThrottle(1);

        var untrusted = new MockHttpServletRequest();
        untrusted.setRemoteAddr("198.51.100.1");
        untrusted.addHeader("X-Real-IP", "203.0.113.5");
        assertEquals(0L, throttle.reserve(untrusted));

        var untrustedSpoof = new MockHttpServletRequest();
        untrustedSpoof.setRemoteAddr("198.51.100.1");
        untrustedSpoof.addHeader("X-Real-IP", "203.0.113.99");
        assertTrue(throttle.reserve(untrustedSpoof) > 0);

        var trusted = new MockHttpServletRequest();
        trusted.setRemoteAddr("127.0.0.1");
        trusted.addHeader("X-Real-IP", "203.0.113.5");
        assertEquals(0L, throttle.reserve(trusted));

        var secondClientThroughProxy = new MockHttpServletRequest();
        secondClientThroughProxy.setRemoteAddr("127.0.0.1");
        secondClientThroughProxy.addHeader("X-Real-IP", "203.0.113.6");
        assertEquals(0L, throttle.reserve(secondClientThroughProxy));
    }
}
