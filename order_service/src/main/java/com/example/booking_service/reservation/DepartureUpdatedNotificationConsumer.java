package com.example.booking_service.reservation;

import com.example.booking_service.config.RabbitMQConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

/**
 * Listens for catalog tour.departure.updated.v1 events and creates in-app notifications
 * for the assigned tour guide when vehicle, meeting point, or schedule changes.
 */
@Component
public class DepartureUpdatedNotificationConsumer {
    private static final Logger log = LoggerFactory.getLogger(DepartureUpdatedNotificationConsumer.class);

    private final JdbcTemplate jdbc;
    private final UserNotificationService notifications;
    private final ObjectMapper json;

    public DepartureUpdatedNotificationConsumer(JdbcTemplate jdbc, UserNotificationService notifications, ObjectMapper json) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.json = json;
    }

    @RabbitListener(queues = RabbitMQConfig.GUIDE_DEPARTURE_UPDATED_QUEUE)
    @Transactional
    public void onDepartureUpdated(Message message) {
        if (message == null || message.getBody() == null) return;
        handlePayload(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    public void handlePayload(String rawJson) {
        try {
            JsonNode root = json.readTree(rawJson);
            JsonNode payload = root.path("payload").isObject() ? root.path("payload") : root;
            int departureId = payload.hasNonNull("departureId") ? payload.path("departureId").asInt(-1)
                    : payload.path("id").asInt(-1);
            if (departureId < 1) return;

            Integer guideId = jdbc.queryForList("""
                    SELECT guide_account_id FROM departure_guide_assignment
                    WHERE departure_id=? AND COALESCE(status,'ASSIGNED') <> 'DECLINED'
                    """, Integer.class, departureId).stream().findFirst().orElse(null);
            if (guideId == null) return;

            String changeType = payload.path("changeType").asText("UPDATED");
            String body = switch (changeType) {
                case "VEHICLE_UPDATED" -> "Phương tiện cho chuyến #" + departureId + " vừa được cập nhật.";
                case "MEETING_POINT_UPDATED" -> "Điểm đón của chuyến #" + departureId + " vừa thay đổi. Vui lòng kiểm tra lại.";
                case "OPENED" -> "Chuyến #" + departureId + " đã mở bán / cập nhật trạng thái vận hành.";
                default -> "Lịch khởi hành chuyến #" + departureId + " vừa được cập nhật.";
            };
            notifications.notifyUser(
                    guideId,
                    "DEPARTURE_UPDATED",
                    "Cập nhật chuyến #" + departureId,
                    body,
                    "DEPARTURE",
                    departureId,
                    "/chuyen/" + departureId);
        } catch (Exception e) {
            log.warn("Failed to process tour.departure.updated.v1 for guide notification: {}", e.getMessage());
        }
    }
}
