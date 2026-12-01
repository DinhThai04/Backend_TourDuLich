package com.example.notification_service.service;

import com.example.notification_service.domain.MailOutboxItem;
import com.example.notification_service.domain.MailPayload;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URI;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static org.springframework.web.util.HtmlUtils.htmlEscape;

@Component
public class TicketReceiptMail {
    private static final DateTimeFormatter VIETNAM_DATE = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private final RestClient booking;
    private final String publicBaseUrl;
    private final String ticketKey;

    public TicketReceiptMail(
            @Value("${app.services.booking-base-url:http://booking-service:8081/booking}") String bookingBase,
            @Value("${NOTIFICATION_INTERNAL_KEY:}") String ticketKey,
            @Value("${MAIL_FRONTEND_BASE_URL:http://localhost:5173}") String publicBaseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.booking = RestClient.builder().baseUrl(bookingBase).requestFactory(factory).build();
        this.ticketKey = ticketKey;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    public MailPayload enrich(MailOutboxItem item, MailPayload original) {
        if (item.bookingId() == null || !("PAYMENT_SUCCEEDED".equals(item.eventType())
                || original.subject().startsWith("SGU Tour - Payment received for booking #"))) return original;
        var ticket = booking.get().uri("/internal/booking/bookings/{id}/ticket-mail", item.bookingId())
                .header("X-Internal-Notification-Key", ticketKey).retrieve().body(Ticket.class);
        if (ticket == null) throw new IllegalStateException("Ticket data is unavailable");
        return render(item.bookingId(), ticket, publicBaseUrl);
    }

    static MailPayload render(int id, Ticket ticket, String base) {
        String link = base + "/profile?bookingId=" + id + "#don-dat-tour";
        String amount = ticket.amountVnd() == null ? "Xem trong hóa đơn"
                : NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(ticket.amountVnd()) + " ₫";
        String departure = date(ticket.departure());
        String returns = date(ticket.returns());
        String pickup = ticket.pickup() == null ? "Xem thông tin điểm đón trong hồ sơ đặt chỗ"
                : (ticket.pickup().arrivalTime() == null ? "" : ticket.pickup().arrivalTime() + " · ") + ticket.pickup().address();
        String subject = "SGU Tour · Thanh toán thành công · Đơn #" + id;
        String thumbCell = safeCover(ticket.cover()) ? """
                <td width="116" valign="top" style="padding-right:16px">
                  <img src="%s" alt="Ảnh tour" width="112" height="84" style="width:112px;height:84px;object-fit:cover;border-radius:10px;display:block;border:1px solid #d7e5e1">
                </td>
                """.formatted(htmlEscape(ticket.cover())) : "";
        String html = """
                <div lang="vi" style="background:#edf4f2;padding:20px 10px;font-family:Arial,Helvetica,sans-serif;color:#172b2a">
                <div style="max-width:600px;margin:0 auto;background:#ffffff;border:1px solid #d7e5e1;border-radius:14px;overflow:hidden">
                <table width="100%%" cellpadding="0" cellspacing="0" style="background:#134c45;color:#ffffff">
                <tr>
                  <td style="padding:16px 24px;font-size:20px;font-weight:bold;letter-spacing:0.2px">SGU Tour</td>
                  <td align="right" style="padding:16px 24px">
                    <span style="background:#1e786a;color:#e6fffa;font-size:12px;font-weight:bold;padding:5px 11px;border-radius:999px;display:inline-block">Thanh toán thành công</span>
                  </td>
                </tr>
                </table>
                <div style="padding:22px 24px">
                <table width="100%%" cellpadding="0" cellspacing="0" style="margin-bottom:18px">
                <tr>
                  %s
                  <td valign="top">
                    <p style="margin:0 0 6px;color:#166454;font-size:13px;font-weight:bold">Đơn hàng #%d · Mã chuyến %s</p>
                    <h1 style="font-size:19px;line-height:1.35;margin:0;color:#102a28">%s</h1>
                  </td>
                </tr>
                </table>
                <table width="100%%" cellpadding="8" cellspacing="0" style="background:#f4f9f7;border:1px solid #dfece8;border-radius:10px;font-size:14px">
                <tr><th align="left" width="130" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Khởi hành</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%s</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Kết thúc</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%s</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Hành khách</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%d khách</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600;border-bottom:1px solid #e4efec">Điểm đón</th><td style="color:#172b2a;border-bottom:1px solid #e4efec">%s</td></tr>
                <tr><th align="left" style="color:#4b6360;font-weight:600">Tổng thanh toán</th><td style="color:#134c45;font-size:16px"><strong>%s</strong></td></tr>
                </table>
                <p style="margin:20px 0 14px"><a href="%s" style="background:#1e786a;color:#ffffff;padding:11px 20px;border-radius:8px;text-decoration:none;font-weight:bold;font-size:14px;display:inline-block">Mở vé điện tử</a></p>
                <p style="margin:0;color:#526361;font-size:13px;line-height:1.5">Đăng nhập để xem mã QR check-in và thông tin mới nhất của chuyến đi. Giờ hiển thị theo giờ Việt Nam.</p>
                </div></div></div>
                """.formatted(thumbCell, id, htmlEscape(ticket.tourCode()), htmlEscape(ticket.title()),
                htmlEscape(departure), htmlEscape(returns), ticket.passengers(), htmlEscape(pickup), htmlEscape(amount), htmlEscape(link));
        String text = subject + "\n" + ticket.title() + "\nMã chuyến: " + ticket.tourCode() + "\nKhởi hành: "
                + departure + "\nKết thúc: " + returns + "\nHành khách: " + ticket.passengers() + "\nĐiểm đón: " + pickup
                + "\nTổng tiền: " + amount + "\nMở vé điện tử: " + link;
        return new MailPayload(1, subject, html, text);
    }

    private static boolean safeCover(String input) {
        if (input == null) return false;
        try {
            var url = URI.create(input);
            return "https".equals(url.getScheme()) && "res.cloudinary.com".equals(url.getHost())
                    && url.getUserInfo() == null && url.getPath().contains("/image/upload/");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String date(String value) {
        return value == null || value.isBlank() ? "Xem trên vé" : LocalDateTime.parse(value).format(VIETNAM_DATE);
    }

    record Ticket(String title, String tourCode, String departure, String returns, String cover,
                  int passengers, BigDecimal amountVnd, Pickup pickup) {}
    record Pickup(String address, String arrivalTime) {}
}
