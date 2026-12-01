package com.sgutour.catalog.tour;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import com.sgutour.catalog.tour.controller.TourDepartureController;
import com.sgutour.catalog.tour.dto.response.DepartureCapacityResponse;
import com.sgutour.catalog.tour.service.TourDepartureService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = TourDepartureController.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class})
class DepartureCapacityAccessTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    TourDepartureService service;

    @MockBean
    CustomJwtDecoder decoder;

    @Test
    void anonymousAndCustomerCannotReadOperationalCapacityBreakdown() throws Exception {
        mvc.perform(get("/tour/tour-departures/9/capacity"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/tour/tour-departures/9/capacity").with(jwt().jwt(j -> j.subject("2"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void authorizedStaffCanReadCapacityBreakdown() throws Exception {
        when(service.capacity(9)).thenReturn(new DepartureCapacityResponse(
                9, 1, "T-1", LocalDateTime.now().plusDays(10), LocalDateTime.now().plusDays(12),
                20, 15, 0L, 5, 0, 0, 0, true, false, List.of(), List.of(), List.of()));

        for (String role : new String[]{"SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_UPDATE", "PERM:SHOP_CHANGE_CREATE"}) {
            mvc.perform(get("/tour/tour-departures/9/capacity")
                            .with(jwt().authorities(new SimpleGrantedAuthority(role))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.availableSeats").value(15));
        }
        verify(service, org.mockito.Mockito.times(3)).capacity(9);
    }
}
