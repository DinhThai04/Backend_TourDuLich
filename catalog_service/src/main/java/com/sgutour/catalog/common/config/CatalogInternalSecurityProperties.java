package com.sgutour.catalog.common.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@Data
public class CatalogInternalSecurityProperties {
    @Value("${app.internal.api-key:}")
    private String apiKey;

    @Value("${app.tour.internal.internal-key:}")
    private String tourInternalKey;

    @Value("${app.pricing.internal.internal-key:}")
    private String pricingInternalKey;

    @Value("${app.file.internal.internal-key:}")
    private String fileInternalKey;

    @Value("${app.search.internal.internal-key:}")
    private String searchInternalKey;
}
