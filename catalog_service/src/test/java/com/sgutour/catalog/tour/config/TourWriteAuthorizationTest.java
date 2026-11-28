package com.sgutour.catalog.tour.config;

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

@WebMvcTest(controllers = TourWriteAuthorizationTest.TestApi.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class, TourWriteAuthorizationTest.TestApi.class})
class TourWriteAuthorizationTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    CustomJwtDecoder decoder;

    @RestController
    static class TestApi {
        @GetMapping("/tours/list")
        String read() { return "ok"; }

        @PostMapping("/tours")
        String write() { return "ok"; }

        @PostMapping("/tour-departures/1/hold")
        String hold() { return "ok"; }
    }

    @Test
    void anonymousCannotWrite() throws Exception {
        mvc.perform(post("/tour/tours")).andExpect(status().isUnauthorized());
    }

    @Test
    void customerCannotWrite() throws Exception {
        mvc.perform(post("/tour/tours").with(jwt().jwt(j -> j.subject("2"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminAndDelegatedPermissionCanWrite() throws Exception {
        for (String permission : new String[]{"SGU_SUPER_ADMIN", "PERM:TOURS_CREATE"}) {
            mvc.perform(post("/tour/tours").with(jwt().authorities(new SimpleGrantedAuthority(permission))))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void holdIsNotExposedToPublicUsers() throws Exception {
        mvc.perform(post("/tour/tour-departures/1/hold")).andExpect(status().isUnauthorized());
        mvc.perform(post("/tour/tour-departures/1/hold").with(jwt().jwt(j -> j.subject("2"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void publicReadRemainsAvailable() throws Exception {
        mvc.perform(get("/tour/tours/list")).andExpect(status().isOk());
    }
}
