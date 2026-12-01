package com.example.booking_service.reservation;

import com.example.booking_service.config.BookingMailOutboxPublisher;
import com.example.booking_service.notification.MailEventType;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Component
public class BookingMailEvents {
    private static final DateTimeFormatter VIETNAM_DATE = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private final JdbcTemplate jdbc;
    private final BookingMailOutboxPublisher publisher;
    private final Clock clock;
    private final AuthInternalClient authClient;
    private final TourInternalClient tourClient;
    private final String publicBaseUrl;

    public BookingMailEvents(JdbcTemplate jdbc, BookingMailOutboxPublisher publisher, Clock clock,
                             AuthInternalClient authClient, TourInternalClient tourClient,
                             @Value("${MAIL_FRONTEND_BASE_URL:http://localhost:5173}") String publicBaseUrl) {
        this.jdbc = jdbc; this.publisher = publisher; this.clock = clock;
        this.authClient = authClient; this.tourClient = tourClient;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    public void enqueue(int bookingId, MailEventType type, LocalDateTime holdUntil) {
        // Get booking basic info
        var booking = jdbc.queryForMap("SELECT account_id, tour_departure_id FROM booking WHERE id=?", bookingId);
        int accountId = ((Number) booking.get("account_id")).intValue();
        int departureId = ((Number) booking.get("tour_departure_id")).intValue();

        // Get user info via Auth internal API
        String email, username;
        try {
            Map<String, Object> user = authClient.getUserById((long) accountId);
            email = (String) user.get("email");
            username = (String) user.get("username");
        } catch (Exception e) {
            throw new IllegalStateException("Cannot fetch user info for booking " + bookingId, e);
        }

        // Get tour info via Tour internal API
        String tourTitle;
        LocalDateTime departureDate;
        try {
            Map<String, Object> departure = tourClient.getDeparture(departureId);
            Object titleObj = departure.get("tour_title");
            tourTitle = (titleObj instanceof String s && !s.isBlank()) ? s : tourIdLabel(departure.get("tour_id"));
            departureDate = date(departure.get("departure_date"));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot fetch tour info for booking " + bookingId, e);
        }

        // Get passenger count
        int passengers = jdbc.queryForObject("SELECT COUNT(*) FROM customer WHERE booking_id=?", Integer.class, bookingId);

        String eventKey = "booking:" + bookingId + ":" + type.name().toLowerCase();
        String label = switch (type) {
            case BOOKING_CREATED -> "Đã giữ chỗ";
            case BOOKING_EXPIRED -> "Đã hết hạn giữ chỗ";
            case BOOKING_CANCELLED -> "Đã hủy đặt chỗ";
            default -> "Cập nhật đơn đặt tour";
        };
        String subject = "SGU Tour · " + label + " (#" + bookingId + ")";
        String badgeBg = switch (type) {
            case BOOKING_CREATED -> "#d97706";
            case BOOKING_EXPIRED, BOOKING_CANCELLED -> "#dc2626";
            default -> "#1e786a";
        };
        String departureStr = departureDate != null ? departureDate.format(VIETNAM_DATE) : "Xem trong hồ sơ đặt chỗ";
        String holdUntilStr = holdUntil != null ? holdUntil.format(VIETNAM_DATE) : null;
        String detailLink = publicBaseUrl + "/profile?bookingId=" + bookingId + "#don-dat-tour";
        String holdRow = holdUntilStr != null
                ? "<tr><th align=\"left\" style=\"color:#4b6360;font-weight:600\">Hạn thanh toán</th><td style=\"color:#b45309;font-weight:bold\">Trước " + escapeHtml(holdUntilStr) + "</td></tr>"
                : "";
        String ctaLabel = type == MailEventType.BOOKING_CREATED ? "Xem đơn & Thanh toán ngay" : "Xem chi tiết đơn hàng";
        String noteText = switch (type) {
            case BOOKING_CREATED -> "Chỗ của bạn đang được giữ tạm thời. Vui lòng hoàn tất thanh toán trước thời hạn để hệ thống xuất vé điện tử.";
            case BOOKING_EXPIRED -> "Đơn giữ chỗ đã quá thời hạn thanh toán nên hệ thống tự động giải phóng ghế. Bạn có thể đặt lại chuyến khác bất cứ lúc nào.";
            case BOOKING_CANCELLED -> "Đơn đặt tour của bạn đã được hủy theo yêu cầu. Nếu cần hỗ trợ thêm, vui lòng liên hệ đội ngũ SGU Tour.";
            default -> "Đăng nhập SGU Tour để theo dõi trạng thái mới nhất của đơn đặt tour.";
        };
        String html = """
                <div lang="vi" style="background:#edf4f2;padding:20px 10px;font-family:Arial,Helvetica,sans-serif;color:#172b2a">
                <div style="max-width:600px;margin:0 auto;background:#ffffff;border:1px solid #d7e5e1;border-radius:14px;overflow:hidden">
                <table width="100%%" cellpadding="0" cellspacing="0" style="background:#134c45;color:#ffffff">
                <tr>
                  <td style="padding:16px 24px;font-size:20px;font-weight:bold;letter-spacing:0.2px">SGU Tour</td>
                  <td align="right" style="padding:16px 24px">
                    <span style="background:%s;color:#ffffff;font-size:12px;font-weight:bold;padding:5px 11px;border-radius:999px;display:inline-block">%s</span>
                  </td>
                </tr>
                </table>
                <div style="padding:22px 24px">
                <p style="margin:0 0 8px;color:#4b6360;font-size:14px">Xin chào <strong style="color:#172b2a">%s</strong>,</p>
                <h1 style="font-size:19px;line-height:1.35;margin:0 0 16px;color:#102a28">%s</h1>
                <table width="100%%" cellpadding="8" cellspacing="0" style="background:#f4f9f7;border:1px solid #dfece8;border-radius:10px;font-size:14px">
                <tr><th align="left" width="135" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Mã đơn hàng</th><td style="color:#172b2a;font-weight:bold;border-bottom:1px solid #e4efec">#%d</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Trạng thái</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%s</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Khởi hành</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%s</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600%s">Số lượng khách</th><td style="color:#172b2a%s">%d khách</td></tr>
                %s
                </table>
                <p style="margin:20px 0 14px"><a href="%s" style="background:#1e786a;color:#ffffff;padding:11px 20px;border-radius:8px;text-decoration:none;font-weight:bold;font-size:14px;display:inline-block">%s</a></p>
                <p style="margin:0;color:#526361;font-size:13px;line-height:1.5">%s</p>
                </div></div></div>
                """.formatted(
                badgeBg, escapeHtml(label),
                escapeHtml(username), escapeHtml(tourTitle),
                bookingId, escapeHtml(label), escapeHtml(departureStr),
                holdUntilStr != null ? ";border-bottom:1px solid #e4efec" : "",
                holdUntilStr != null ? ";border-bottom:1px solid #e4efec" : "",
                passengers, holdRow,
                escapeHtml(detailLink), escapeHtml(ctaLabel), escapeHtml(noteText));
        String text = "Xin chào " + username + ",\nĐơn hàng #" + bookingId + " (" + tourTitle + ") · " + label
                + ".\nKhởi hành: " + departureStr
                + "\nSố lượng khách: " + passengers + "."
                + (holdUntilStr != null ? "\nHạn thanh toán: Trước " + holdUntilStr : "")
                + "\nChi tiết đơn: " + detailLink;
        String scheduledAt = LocalDateTime.now(clock).format(DateTimeFormatter.ISO_DATE_TIME);

        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("eventKey", eventKey);
        payload.put("eventType", type.name());
        payload.put("sourceService", "booking-service");
        payload.put("bookingId", bookingId);
        payload.put("accountId", accountId);
        payload.put("recipient", email);
        payload.put("subject", subject);
        payload.put("html", html);
        payload.put("text", text);
        payload.put("scheduledAt", scheduledAt);

        String payloadJson;
        try {
            payloadJson = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize mail payload for booking " + bookingId, e);
        }
        publisher.sendNow(payloadJson);
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static LocalDateTime date(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime date) return date;
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof String s && !s.isBlank()) {
            return LocalDateTime.parse(s.contains(" ") && !s.contains("T") ? s.replace(' ', 'T') : s);
        }
        if (value instanceof java.util.List<?> list && list.size() >= 5) {
            int y = ((Number) list.get(0)).intValue();
            int m = ((Number) list.get(1)).intValue();
            int d = ((Number) list.get(2)).intValue();
            int h = ((Number) list.get(3)).intValue();
            int min = ((Number) list.get(4)).intValue();
            int sec = list.size() > 5 ? ((Number) list.get(5)).intValue() : 0;
            return LocalDateTime.of(y, m, d, h, min, sec);
        }
        throw new IllegalStateException("Unexpected date value: " + value.getClass().getName());
    }

    static String tourIdLabel(Object value) {
        if (value == null) return "Tour";
        return "Tour #" + value;
    }
}