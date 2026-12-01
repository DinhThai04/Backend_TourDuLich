package com.sgutour.catalog.tour;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import com.sgutour.catalog.tour.controller.TourController;
import com.sgutour.catalog.tour.dto.response.TourResponse;
import com.sgutour.catalog.tour.service.TourService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = TourController.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class})
class TourImageControllerTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    TourService tourService;

    @MockBean
    CustomJwtDecoder decoder;

    @Test
    void retryImagesRequiresToursUpdateAuthority() throws Exception {
        var file = new MockMultipartFile("files", "a.png", "image/png", new byte[]{1, 2, 3});

        mvc.perform(multipart("/tour/tours/42/images").file(file))
                .andExpect(status().isUnauthorized());

        mvc.perform(multipart("/tour/tours/42/images").file(file)
                        .with(jwt().jwt(j -> j.subject("7"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(tourService);
    }

    @Test
    void adminAndDelegatedAuthorityCanRetryImages() throws Exception {
        var file = new MockMultipartFile("files", "a.png", MediaType.IMAGE_PNG_VALUE, new byte[]{1, 2, 3});
        when(tourService.retryTourImages(eq(42), anyList())).thenReturn(TourResponse.builder().id(42).build());

        mvc.perform(multipart("/tour/tours/42/images").file(file)
                        .with(jwt().authorities(new SimpleGrantedAuthority("PERM:TOURS_UPDATE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.id").value(42));

        verify(tourService).retryTourImages(eq(42), anyList());
    }
}
