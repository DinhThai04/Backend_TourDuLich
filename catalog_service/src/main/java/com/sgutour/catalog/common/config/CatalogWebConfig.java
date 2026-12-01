package com.sgutour.catalog.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class CatalogWebConfig implements WebMvcConfigurer {
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        configurer.addPathPrefix("/tour", HandlerTypePredicate.forBasePackage("com.sgutour.catalog.tour"));
        configurer.addPathPrefix("/pricing", HandlerTypePredicate.forBasePackage("com.sgutour.catalog.pricing"));
        configurer.addPathPrefix("/file", HandlerTypePredicate.forBasePackage("com.sgutour.catalog.file"));
        configurer.addPathPrefix("/search", HandlerTypePredicate.forBasePackage("com.sgutour.catalog.search"));
    }
}
