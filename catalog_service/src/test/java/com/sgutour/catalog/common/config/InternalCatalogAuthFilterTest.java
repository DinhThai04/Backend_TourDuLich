package com.sgutour.catalog.common.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class InternalCatalogAuthFilterTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private InternalCatalogAuthFilter filter() {
        var props = new CatalogInternalSecurityProperties();
        props.setApiKey("unified-secret");
        props.setTourInternalKey("tour-secret");
        props.setPricingInternalKey("pricing-secret");
        props.setFileInternalKey("file-secret");
        props.setSearchInternalKey("search-secret");
        return new InternalCatalogAuthFilter(props);
    }

    @Test
    void rejectsMissingOrWrongInternalKeyAcrossAllInternalPrefixes() throws Exception {
        var filter = filter();
        for (String path : new String[]{
                "/tour/internal/tour/departures/1",
                "/pricing/internal/pricing/prices/1",
                "/file/internal/file/files/verify",
                "/search/internal/search/ping"}) {
            var req = new MockHttpServletRequest("GET", path);
            var res = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(req, res, chain);
            assertEquals(401, res.getStatus(), "Expected 401 for missing key on " + path);
            assertNull(chain.getRequest());

            var badReq = new MockHttpServletRequest("GET", path);
            badReq.addHeader("X-Internal-Api-Key", "wrong-secret");
            var badRes = new MockHttpServletResponse();
            var badChain = new MockFilterChain();
            filter.doFilter(badReq, badRes, badChain);
            assertEquals(401, badRes.getStatus(), "Expected 401 for wrong key on " + path);
        }
    }

    @Test
    void acceptsUnifiedInternalApiKeyAndSetsPrincipal() throws Exception {
        var filter = filter();
        var req = new MockHttpServletRequest("POST", "/tour/internal/tour/departures/5/hold");
        req.addHeader("X-Internal-Api-Key", "unified-secret");
        var res = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(req, res, chain);
        assertEquals(200, res.getStatus());
        assertNotNull(chain.getRequest());
        assertEquals("internal-tour-service", SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    }

    @Test
    void acceptsLegacyPerModuleHeadersDuringTransition() throws Exception {
        var filter = filter();

        var pricingReq = new MockHttpServletRequest("GET", "/pricing/internal/pricing/prices/1");
        pricingReq.addHeader("X-Internal-Pricing-Key", "pricing-secret");
        var pricingRes = new MockHttpServletResponse();
        var pricingChain = new MockFilterChain();
        filter.doFilter(pricingReq, pricingRes, pricingChain);
        assertEquals(200, pricingRes.getStatus());
        assertNotNull(pricingChain.getRequest());
        assertEquals("internal-pricing-service", SecurityContextHolder.getContext().getAuthentication().getPrincipal());

        SecurityContextHolder.clearContext();

        var fileReq = new MockHttpServletRequest("POST", "/file/internal/file/files/verify");
        fileReq.addHeader("X-Internal-File-Key", "file-secret");
        var fileRes = new MockHttpServletResponse();
        var fileChain = new MockFilterChain();
        filter.doFilter(fileReq, fileRes, fileChain);
        assertEquals(200, fileRes.getStatus());
        assertNotNull(fileChain.getRequest());
        assertEquals("internal-file-service", SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    }

    @Test
    void ignoresNonInternalPaths() throws Exception {
        var filter = filter();
        var req = new MockHttpServletRequest("GET", "/tour/tours");
        var res = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(req, res, chain);
        assertEquals(200, res.getStatus());
        assertNotNull(chain.getRequest());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
