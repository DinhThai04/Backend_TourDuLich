package com.sgutour.catalog.pricing;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import com.sgutour.catalog.pricing.controller.InternalPricingController;
import com.sgutour.catalog.pricing.entity.TourPrice;
import com.sgutour.catalog.pricing.repository.TourPriceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = InternalPricingController.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class})
class InternalPricingContractTest {
    @Autowired MockMvc mvc;
    @MockBean CustomJwtDecoder decoder;
    @MockBean TourPriceRepository prices;

    @Test void bookingAndTourConsumersReceiveAKeyProtectedArrayOfPrices() throws Exception {
        String path = "/pricing/internal/pricing/prices/batch";
        when(prices.findAllById(List.of(11L))).thenReturn(List.of(
                TourPrice.builder().id(11L).adultPrice(new BigDecimal("3200000")).infantPrice(BigDecimal.ZERO).build()));
        mvc.perform(post(path).contentType("application/json").content("[11]"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).contentType("application/json").content("[11,11]")
                        .header("X-Internal-Pricing-Key", "test-pricing-internal-key-012345678901234567890123456789"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(11))
                .andExpect(jsonPath("$[0].adultPrice").value(3200000))
                .andExpect(jsonPath("$[0].infantPrice").value(0));
        verify(prices).findAllById(List.of(11L));
    }
}
