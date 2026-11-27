package com.sgutour.catalog.tour.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class CatalogSnapshotAccessFilterTest {

    @Test
    void requiresConfiguredCatalogKeyWhenPresent() throws Exception {
        var filter = new CatalogSnapshotAccessFilter("snapshot-secret");

        var missing = new MockHttpServletRequest("GET", "/tour/tours/search-snapshot");
        var missingRes = new MockHttpServletResponse();
        var missingChain = new MockFilterChain();
        filter.doFilter(missing, missingRes, missingChain);
        assertEquals(401, missingRes.getStatus());
        assertNull(missingChain.getRequest());

        var valid = new MockHttpServletRequest("GET", "/tour/tours/search-snapshot");
        valid.addHeader("X-Catalog-Key", "snapshot-secret");
        var validRes = new MockHttpServletResponse();
        var validChain = new MockFilterChain();
        filter.doFilter(valid, validRes, validChain);
        assertEquals(200, validRes.getStatus());
        assertNotNull(validChain.getRequest());
    }

    @Test
    void allowsOnlyLoopbackWhenKeyIsUnset() throws Exception {
        var filter = new CatalogSnapshotAccessFilter("");

        var remote = new MockHttpServletRequest("GET", "/tour/tours/search-snapshot");
        remote.setRemoteAddr("203.0.113.5");
        var remoteRes = new MockHttpServletResponse();
        filter.doFilter(remote, remoteRes, new MockFilterChain());
        assertEquals(401, remoteRes.getStatus());

        var loopback = new MockHttpServletRequest("GET", "/tour/tours/search-snapshot");
        loopback.setRemoteAddr("127.0.0.1");
        var loopbackRes = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filter.doFilter(loopback, loopbackRes, chain);
        assertEquals(200, loopbackRes.getStatus());
        assertNotNull(chain.getRequest());
    }
}
