package com.sgutour.catalog.pricing.config;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PricingWriteAuthorizationTest.TestApi.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class, PricingWriteAuthorizationTest.TestApi.class})
class PricingWriteAuthorizationTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    CustomJwtDecoder decoder;

    @RestController
    static class TestApi {
        @GetMapping("/prices")
        String read() { return "ok"; }

        @GetMapping("/prices/{id}")
        String readOne() { return "ok"; }

        @PostMapping("/prices")
        String write() { return "ok"; }

        @PostMapping("/prices/batch")
        String batch() { return "ok"; }
    }

    @Test
    void anonymousCannotWrite() throws Exception {
        mvc.perform(post("/pricing/prices")).andExpect(status().isUnauthorized());
    }

    @Test
    void customerCannotWrite() throws Exception {
        mvc.perform(post("/pricing/prices").with(jwt().jwt(j -> j.subject("2"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminAndDelegatedPermissionCanWrite() throws Exception {
        for (String permission : new String[]{"SGU_SUPER_ADMIN", "PERM:PRICE_CREATE"}) {
            mvc.perform(post("/pricing/prices").with(jwt().authorities(new SimpleGrantedAuthority(permission))))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void publicReadRemainsAvailable() throws Exception {
        mvc.perform(get("/pricing/prices/1")).andExpect(status().isOk());
        mvc.perform(get("/pricing/prices")).andExpect(status().isUnauthorized());
    }

    @Test
    void publicBatchIsReadOnlyAndAccessible() throws Exception {
        mvc.perform(post("/pricing/prices/batch")).andExpect(status().isOk());
    }
}
