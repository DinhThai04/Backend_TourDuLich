package com.sgutour.order;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

final class OrderExceptionHandlers {
    private OrderExceptionHandlers() {
    }

    @RestControllerAdvice(basePackages = "com.example.booking_service")
    static class Booking extends com.example.booking_service.exception.GlobalExceptionHandler {
    }

    @RestControllerAdvice(basePackages = "com.example.payment_service")
    static class Payment extends com.example.payment_service.exception.GlobalExceptionHandler {
    }

    @RestControllerAdvice(basePackages = "com.example.invoice_service")
    static class Invoice extends com.example.invoice_service.exception.GlobalExceptionHandler {
    }

    @RestControllerAdvice(basePackages = "com.example.notification_service")
    static class Notification extends com.example.notification_service.controller.NotificationExceptionHandler {
    }

    @RestControllerAdvice(basePackages = "com.example.reporting_service")
    static class Reporting extends com.example.reporting_service.controller.ReportingExceptionHandler {
    }

    // Routing failures can occur before Spring selects a domain controller.
    @Order(Ordered.LOWEST_PRECEDENCE)
    @RestControllerAdvice
    static class Routing {
        @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
        ResponseEntity<Map<String, Object>> wrongMethod(HttpServletRequest request,
                HttpRequestMethodNotSupportedException failure) throws HttpRequestMethodNotSupportedException {
            if (!usesLegacyEnvelope(request)) throw failure;
            return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(failure.getHeaders())
                    .body(Map.of("code", 1405, "message", "Phương thức HTTP không được hỗ trợ"));
        }

        @ExceptionHandler(NoResourceFoundException.class)
        ResponseEntity<Map<String, Object>> missingResource(HttpServletRequest request,
                NoResourceFoundException failure) throws NoResourceFoundException {
            if (!usesLegacyEnvelope(request)) throw failure;
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("code", 1404, "message", "Không tìm thấy tài nguyên"));
        }

        private boolean usesLegacyEnvelope(HttpServletRequest request) {
            String path = request.getServletPath();
            if (path == null || path.isEmpty()) {
                path = request.getRequestURI();
            }
            return path != null && (path.startsWith("/booking/") || path.startsWith("/payment/") || path.startsWith("/invoice/"));
        }
    }
}
