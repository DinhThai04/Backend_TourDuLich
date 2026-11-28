package com.example.booking_service.reservation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TicketQrService {
    private static final String PREFIX = "SGU1.";
    private static final int MAX_RESOLVES_PER_MINUTE = 60;

    public record TicketTokenResponse(String token, String expiresAt) {}
    public record ResolvedPassenger(int customerId, String fullName, DepartureManifestService.Attendance status,
                                    String note, String method) {}
    public record QrResolveResponse(int bookingId, int departureId, List<ResolvedPassenger> passengers) {}

    private final JdbcTemplate jdbc;
    private final BookingAccess access;
    private final DepartureManifestService manifestService;
    private final ObjectMapper json;
    private final Clock clock;
    private final String secret;
    private final ConcurrentHashMap<Integer, Deque<Long>> rateLimiter = new ConcurrentHashMap<>();

    public TicketQrService(
            JdbcTemplate jdbc,
            BookingAccess access,
            DepartureManifestService manifestService,
            ObjectMapper json,
            Clock clock,
            @Value("${app.ticket.qr-secret:sgu-tour-dev-ticket-qr-secret-key-32b}") String secret) {
        this.jdbc = jdbc;
        this.access = access;
        this.manifestService = manifestService;
        this.json = json;
        this.clock = clock;
        this.secret = secret;
    }

    public TicketTokenResponse issueToken(int bookingId) {
        int actor = access.accountId();
        var rows = jdbc.queryForList(
                "SELECT id, account_id, status, tour_departure_id FROM booking WHERE id=?", bookingId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn đặt tour.");
        }
        var row = rows.getFirst();
        int owner = ((Number) row.get("account_id")).intValue();
        if (owner != actor && !access.admin() && !access.can("DEPARTURES_OPERATE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Đơn đặt tour không thuộc tài khoản đăng nhập.");
        }
        if (!"CONFIRMED".equals(row.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chỉ cấp mã QR cho đơn đã xác nhận thanh toán.");
        }
        int departureId = ((Number) row.get("tour_departure_id")).intValue();
        Instant expires = clock.instant().plusSeconds(7L * 24 * 3600);
        String token = sign(bookingId, departureId, expires.getEpochSecond());
        return new TicketTokenResponse(token, LocalDateTime.ofInstant(expires, ZoneOffset.UTC).toString() + "Z");
    }

    public QrResolveResponse resolve(int departureId, String token) {
        int actor = access.accountId();
        enforceRateLimit(actor);
        // Ensure caller has access to this departure's manifest (operators or assigned guide)
        var manifest = manifestService.get(departureId);

        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Thiếu mã QR.");
        }
        String trimmed = token.strip();
        if (!trimmed.startsWith(PREFIX)) {
            if (trimmed.matches("^[0-9]+$") || trimmed.startsWith("SGU-") || trimmed.startsWith("BOOKING:")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_LEGACY: Mã vé cũ không có chữ ký điện tử.");
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Định dạng mã QR không hợp lệ.");
        }

        String[] parts = trimmed.split("\\.");
        if (parts.length != 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Cấu trúc mã QR không hợp lệ.");
        }
        String payloadB64 = parts[1];
        String sigB64 = parts[2];
        String expectedSig = hmacBase64Url(PREFIX + payloadB64);
        if (!MessageDigest.isEqual(
                expectedSig.getBytes(StandardCharsets.UTF_8),
                sigB64.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Chữ ký mã QR không hợp lệ.");
        }

        int bookingId;
        int tokenDepartureId;
        long exp;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(payloadB64);
            JsonNode node = json.readTree(decoded);
            bookingId = node.path("b").asInt(-1);
            tokenDepartureId = node.path("d").asInt(-1);
            exp = node.path("exp").asLong(-1);
            if (bookingId < 1 || tokenDepartureId < 1 || exp < 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Dữ liệu mã QR không hợp lệ.");
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_INVALID: Không giải mã được mã QR.");
        }

        if (clock.instant().getEpochSecond() > exp) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "QR_EXPIRED: Mã QR đã hết hạn.");
        }
        if (tokenDepartureId != departureId) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "QR_WRONG_DEPARTURE: Vé thuộc lịch khởi hành #" + tokenDepartureId + ".");
        }

        var passengers = manifest.passengers().stream()
                .filter(p -> p.bookingId() == bookingId)
                .map(p -> new ResolvedPassenger(p.customerId(), p.name(), p.status(), p.note(), readMethod(departureId, p.customerId())))
                .toList();
        if (passengers.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "QR_INVALID: Không tìm thấy hành khách đã thanh toán cho đơn #" + bookingId + ".");
        }
        return new QrResolveResponse(bookingId, departureId, passengers);
    }

    public String sign(int bookingId, int departureId, long expEpochSeconds) {
        try {
            String payloadJson = json.writeValueAsString(Map.of("b", bookingId, "d", departureId, "exp", expEpochSeconds));
            String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
            String sig = hmacBase64Url(PREFIX + payloadB64);
            return PREFIX + payloadB64 + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot sign ticket QR", e);
        }
    }

    private String readMethod(int departureId, int customerId) {
        try {
            return jdbc.queryForList(
                    "SELECT COALESCE(method, 'MANUAL') FROM departure_attendance WHERE departure_id=? AND customer_id=?",
                    String.class, departureId, customerId).stream().findFirst().orElse("MANUAL");
        } catch (org.springframework.jdbc.BadSqlGrammarException ignored) {
            return "MANUAL";
        }
    }

    private void enforceRateLimit(int actor) {
        long nowMs = clock.millis();
        long cutoff = nowMs - 60_000L;
        Deque<Long> timestamps = rateLimiter.computeIfAbsent(actor, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() < cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= MAX_RESOLVES_PER_MINUTE) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Quét QR quá nhanh. Vui lòng thử lại sau 1 phút.");
            }
            timestamps.addLast(nowMs);
        }
    }

    private String hmacBase64Url(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot compute QR HMAC", e);
        }
    }
}
