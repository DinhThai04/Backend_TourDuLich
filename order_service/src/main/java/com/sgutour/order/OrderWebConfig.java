package com.sgutour.order;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class OrderWebConfig implements WebMvcConfigurer {
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        for (String domain : new String[]{"booking", "payment", "invoice", "notification", "reporting"}) {
            configurer.addPathPrefix("/" + domain, HandlerTypePredicate.forBasePackage("com.example." + domain + "_service"));
        }
    }
}
