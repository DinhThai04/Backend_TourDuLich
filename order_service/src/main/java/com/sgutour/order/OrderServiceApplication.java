package com.sgutour.order;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication
@ComponentScan(
        basePackages = {
                "com.sgutour.order", "com.example.booking_service", "com.example.payment_service",
                "com.example.invoice_service", "com.example.notification_service", "com.example.reporting_service"
        },
        nameGenerator = FullyQualifiedAnnotationBeanNameGenerator.class,
        excludeFilters = {
                @ComponentScan.Filter(type = FilterType.REGEX, pattern = {
                        "com\\.example\\..*ServiceApplication",
                        "com\\.example\\..*\\.(?:SecurityConfig|NotificationSecurityConfig|ReportingSecurityConfig)",
                        "com\\.example\\..*\\..*FeignConfiguration",
                        "com\\.example\\..*\\.(?:Global|Notification|Reporting)ExceptionHandler",
                        "com\\.example\\..*\\.Internal(?:Booking|Payment|Invoice)AuthenticationFilter",
                        "com\\.example\\.(?:payment_service|invoice_service)\\.config\\.CustomJwtDecoder",
                        "com\\.example\\.payment_service\\.config\\.(?:PaymentClockConfig|RequestTracingFilter)",
                        "com\\.example\\.notification_service\\.config\\.MailConfiguration"
                })
        })
@EntityScan({
        "com.example.booking_service.entity", "com.example.payment_service.entity",
        "com.example.invoice_service.entity", "com.example.reporting_service.entity"
})
@EnableJpaRepositories({
        "com.example.booking_service.repository", "com.example.payment_service.repository",
        "com.example.invoice_service.repository", "com.example.reporting_service.repository"
})
@EnableConfigurationProperties(com.example.notification_service.config.MailProperties.class)
@EnableFeignClients(basePackages = {
        "com.example.booking_service.repository.httpclient", "com.example.payment_service.repository.httpclient",
        "com.example.invoice_service.repository.httpclient", "com.example.invoice_service.client"
})
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
