package com.example.booking_service.reservation;

import com.example.booking_service.dto.response.ApiResponse;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/notifications")
public class UserNotificationController {
    private final UserNotificationService service;

    public UserNotificationController(UserNotificationService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<UserNotificationService.NotificationItem>> list(
            @RequestParam(required = false) Boolean unread,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size) {
        return ApiResponse.<List<UserNotificationService.NotificationItem>>builder()
                .result(service.list(unread, page, size)).build();
    }

    @GetMapping("/unread-count")
    public ApiResponse<UserNotificationService.UnreadCount> unreadCount() {
        return ApiResponse.<UserNotificationService.UnreadCount>builder()
                .result(service.unreadCount()).build();
    }

    @PostMapping("/{id}/read")
    public ApiResponse<Map<String, Boolean>> markRead(@PathVariable long id) {
        service.markRead(id);
        return ApiResponse.<Map<String, Boolean>>builder().result(Map.of("read", true)).build();
    }

    @PostMapping("/read-all")
    public ApiResponse<Map<String, Integer>> markAllRead() {
        return ApiResponse.<Map<String, Integer>>builder()
                .result(Map.of("updated", service.markAllRead())).build();
    }
}
