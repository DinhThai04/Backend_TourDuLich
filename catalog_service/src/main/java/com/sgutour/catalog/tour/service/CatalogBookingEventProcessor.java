package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;

@Service
@RequiredArgsConstructor
public class CatalogBookingEventProcessor {

    private static final String CONSUMER_ID = "catalog.booking.hold.expired.v1";

    private final JdbcTemplate jdbc;
    private final InternalDepartureService internalDepartureService;
    private final ObjectMapper objectMapper;

    @Transactional
    public boolean process(Message message) {
        MessageProperties properties = message.getMessageProperties();
        JsonNode root = readBody(message);

        String eventId = firstNonBlank(properties.getMessageId(), text(root, "eventId"));
        String eventType = firstNonBlank(properties.getType(), text(root, "eventType"));
        if (eventId == null || eventId.length() > 36) {
            throw new IllegalArgumentException("Event id is missing or exceeds 36 characters");
        }
        if (eventType == null || eventType.length() > 120) {
            throw new IllegalArgumentException("Event type is missing or exceeds 120 characters");
        }
        String bodyEventId = text(root, "eventId");
        String bodyEventType = text(root, "eventType");
        if (bodyEventId != null && !eventId.equals(bodyEventId)) {
            throw new IllegalArgumentException("Message id does not match event id");
        }
        if (bodyEventType != null && !eventType.equals(bodyEventType)) {
            throw new IllegalArgumentException("Message type does not match event type");
        }

        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        int inserted = jdbc.update("""
                INSERT IGNORE INTO tour_inbox(consumer, event_id, event_type, received_at)
                VALUES (?, ?, ?, ?)
                """, CONSUMER_ID, eventId, eventType, now);
        if (inserted == 0) {
            LocalDateTime processedAt = jdbc.queryForObject("""
                    SELECT processed_at FROM tour_inbox WHERE consumer = ? AND event_id = ?
                    """, LocalDateTime.class, CONSUMER_ID, eventId);
            if (processedAt != null) {
                return false;
            }
            throw new IllegalStateException("An existing tour inbox row is not complete");
        }

        JsonNode data = root.path("payload").isObject() ? root.path("payload") : root;
        if ("booking.hold.expired.v1".equals(eventType)) {
            Integer departureId = number(data, "departureId");
            Integer seats = number(data, "seats");
            Integer bookingId = number(data, "bookingId");
            if (departureId == null || departureId <= 0 || seats == null || seats <= 0) {
                throw new IllegalArgumentException("Invalid booking.hold.expired.v1 payload");
            }
            internalDepartureService.releaseHold(departureId, seats, bookingId);
        }

        int updated = jdbc.update("""
                UPDATE tour_inbox SET processed_at = ?
                WHERE consumer = ? AND event_id = ? AND processed_at IS NULL
                """, now, CONSUMER_ID, eventId);
        if (updated != 1) {
            throw new IllegalStateException("Could not complete tour inbox receipt");
        }
        return true;
    }

    private JsonNode readBody(Message message) {
        try {
            JsonNode root = objectMapper.readTree(message.getBody());
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("Event body must be a JSON object");
            }
            return root;
        } catch (IOException exception) {
            throw new IllegalArgumentException("Event body is not valid JSON", exception);
        }
    }

    private Integer number(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.canConvertToInt()) {
            throw new IllegalArgumentException("Field " + field + " is not an integer");
        }
        return value.intValue();
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || !value.isValueNode() ? null : value.asText();
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }
}
