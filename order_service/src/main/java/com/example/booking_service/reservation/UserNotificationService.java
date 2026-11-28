package com.example.booking_service.reservation;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class UserNotificationService {
    public record NotificationItem(long id, int userId, String type, String title, String body,
                                   String entityType, Integer entityId, String actionUrl,
                                   LocalDateTime readAt, LocalDateTime createdAt) {}
    public record UnreadCount(long unreadCount) {}

    private final JdbcTemplate jdbc;
    private final BookingAccess access;
    private final Clock clock;

    public UserNotificationService(JdbcTemplate jdbc, BookingAccess access, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = clock;
    }

    /** Writes an in-app notification inside the caller's active DB transaction. */
    public void notifyUser(int userId, String type, String title, String body,
                           String entityType, Integer entityId, String actionUrl) {
        jdbc.update("""
                INSERT INTO user_notification(user_id, type, title, body, entity_type, entity_id, action_url, read_at, created_at)
                VALUES (?,?,?,?,?,?,?,NULL,?)
                """, userId, type, title, body, entityType, entityId, actionUrl, LocalDateTime.now(clock).withNano(0));
    }

    /** Idempotent notification helper for scheduled reminders (deduped by userId + type + entityId). */
    public boolean notifyOnce(int userId, String type, String title, String body,
                              String entityType, Integer entityId, String actionUrl) {
        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_notification
                WHERE user_id=? AND type=? AND entity_id=?
                """, Integer.class, userId, type, entityId);
        if (existing != null && existing > 0) return false;
        notifyUser(userId, type, title, body, entityType, entityId, actionUrl);
        return true;
    }

    public List<NotificationItem> list(Boolean unread, int page, int size) {
        int userId = access.accountId();
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tham số phân trang không hợp lệ.");
        }
        String filter = Boolean.TRUE.equals(unread) ? " AND read_at IS NULL "
                : Boolean.FALSE.equals(unread) ? " AND read_at IS NOT NULL " : " ";
        return jdbc.query("""
                SELECT id, user_id, type, title, body, entity_type, entity_id, action_url, read_at, created_at
                FROM user_notification
                WHERE user_id=?""" + filter + """
                ORDER BY created_at DESC, id DESC
                LIMIT ? OFFSET ?
                """, (rs, idx) -> new NotificationItem(
                rs.getLong("id"),
                rs.getInt("user_id"),
                rs.getString("type"),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("entity_type"),
                rs.getObject("entity_id", Integer.class),
                rs.getString("action_url"),
                rs.getObject("read_at", LocalDateTime.class),
                rs.getObject("created_at", LocalDateTime.class)),
                userId, size, page * size);
    }

    public UnreadCount unreadCount() {
        int userId = access.accountId();
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_notification WHERE user_id=? AND read_at IS NULL",
                Long.class, userId);
        return new UnreadCount(count == null ? 0L : count);
    }

    public void markRead(long id) {
        int userId = access.accountId();
        int updated = jdbc.update(
                "UPDATE user_notification SET read_at=? WHERE id=? AND user_id=? AND read_at IS NULL",
                LocalDateTime.now(clock).withNano(0), id, userId);
        if (updated == 0) {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM user_notification WHERE id=? AND user_id=?",
                    Integer.class, id, userId);
            if (exists == null || exists == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy thông báo.");
            }
        }
    }

    public int markAllRead() {
        int userId = access.accountId();
        return jdbc.update(
                "UPDATE user_notification SET read_at=? WHERE user_id=? AND read_at IS NULL",
                LocalDateTime.now(clock).withNano(0), userId);
    }
}
