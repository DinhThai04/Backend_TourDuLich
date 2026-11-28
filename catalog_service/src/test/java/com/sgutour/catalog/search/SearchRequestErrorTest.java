package com.sgutour.catalog.search;

import com.sgutour.catalog.search.controller.TourSearchController;
import com.sgutour.catalog.search.service.TourSearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Malformed or out-of-window search requests must answer 400, never a 500 from the query layer. */
@org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest(controllers = TourSearchController.class)
@org.springframework.context.annotation.Import({
        com.sgutour.catalog.common.config.CatalogWebConfig.class,
        com.sgutour.catalog.common.config.CatalogSecurityConfig.class,
        com.sgutour.catalog.common.config.InternalCatalogAuthFilter.class,
        com.sgutour.catalog.common.config.CatalogInternalSecurityProperties.class})
class SearchRequestErrorTest {
    @org.springframework.boot.test.mock.mockito.MockBean TourSearchService service;
    @org.springframework.boot.test.mock.mockito.MockBean com.sgutour.catalog.common.config.CustomJwtDecoder decoder;
    @org.springframework.beans.factory.annotation.Autowired MockMvc mvc;

    @Test
    void searchWritesAreAbsentAndOnlyAuthorizedOperatorsCanSync() throws Exception {
        mvc.perform(post("/search/tours")).andExpect(status().isUnauthorized());
        for (String code : new String[]{"PERM:TOURS_GET_LIST", "ACCESS_ADMIN", "SGU_SUPER_ADMIN", "PERM:SEARCH_SYNC"}) {
            mvc.perform(post("/search/tours").with(jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(code))))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/search/tours/sync").with(jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ACCESS_ADMIN"))))
                .andExpect(status().isForbidden());
        when(service.sync()).thenReturn(new TourSearchService.SyncResult(2, 2, 0));
        mvc.perform(post("/search/tours/sync").with(jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("PERM:SEARCH_SYNC"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.total").value(2));
    }

    @Test
    void outOfWindowPageIsRejectedByTheServiceGuard() throws Exception {
        when(service.findAll(anyInt(), anyInt())).thenThrow(
                new IllegalArgumentException("Trang quá sâu; chỉ xem được 10000 kết quả đầu tiên"));
        mvc.perform(get("/search/tours").param("page", "10000").param("size", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1400));
    }

    @Test
    void malformedPagingParametersReturnBadRequest() throws Exception {
        mvc.perform(get("/search/tours").param("page", "abc").param("size", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1400));
    }

    @Test
    void missingPagingParametersUseDefaults() throws Exception {
        mvc.perform(get("/search/tours"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000));
    }
}
