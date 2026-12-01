package com.example.booking_service.repository.httpclient;

import com.example.booking_service.config.AuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@FeignClient(name = "auth-service-internal", url = "${app.services.auth-base-url:http://auth-service:8080/auth}", configuration = AuthFeignConfiguration.class)
public interface AuthInternalClient {

    @GetMapping("/internal/auth/users/{id}")
    Map<String, Object> getUserById(@PathVariable("id") Long id);

    @GetMapping("/internal/auth/users/{id}/status")
    Map<String, Object> getUserStatus(@PathVariable("id") Long id);

    @GetMapping("/internal/auth/users/{id}/status")
    Map<String, Object> getUserStatus(@PathVariable("id") Long id,
                                      @RequestParam(value = "startAt", required = false) String startAt,
                                      @RequestParam(value = "endAt", required = false) String endAt);

    @PostMapping("/internal/auth/users/batch")
    List<Map<String, Object>> getUsersBatch(@RequestBody List<Long> ids);

    @PostMapping("/internal/auth/tour-guides/batch")
    List<Map<String, Object>> getTourGuidesBatch(@RequestBody Map<String, Object> request);
}