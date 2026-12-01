package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.common.config.RabbitMQConfig;
import com.sgutour.catalog.file.service.FileService;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Delivers durable Tour-owned events (in-process gallery detach & RabbitMQ departure events). */
@Component
@Slf4j
@ConditionalOnProperty(name = "app.tour.outbox.enabled", havingValue = "true")
public class TourOutboxPublisher {
    private static final int BATCH_SIZE = 25;
    private static final int LEASE_SECONDS = 120;
    private static final int MAX_ATTEMPTS = 12;

    private final JdbcTemplate jdbc;
    private final FileService fileService;
    private final ObjectMapper objectMapper;
    private final RabbitTemplate rabbitTemplate;

    public TourOutboxPublisher(JdbcTemplate jdbc, FileService fileService) {
        this(jdbc, fileService, new ObjectMapper(), null);
    }

    @Autowired
    public TourOutboxPublisher(JdbcTemplate jdbc,
                               FileService fileService,
                               ObjectMapper objectMapper,
                               @Autowired(required = false) RabbitTemplate rabbitTemplate) {
        this.jdbc = jdbc;
        this.fileService = fileService;
        this.objectMapper = objectMapper;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(fixedDelayString = "${app.tour.outbox.poll-interval-ms:1000}")
    @SchedulerLock(name = "catalog_tour_outbox_poll", lockAtMostFor = "PT30S", lockAtLeastFor = "PT1S")
    public void publishPendingEvents() {
        LocalDateTime now = databaseNow();
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                SELECT id, event_id, event_type, aggregate_type, aggregate_id, payload, status, available_at
                FROM tour_outbox
                WHERE event_type IN ('tour.gallery.detach.requested.v1', 'tour.departure.created.v1', 'tour.departure.updated.v1')
                  AND status IN ('PENDING', 'PROCESSING')
                  AND available_at <= ?
                ORDER BY id
                LIMIT ?
                """, Timestamp.valueOf(now), BATCH_SIZE);

        candidates.forEach(this::deliverIfClaimed);
    }

    private void deliverIfClaimed(Map<String, Object> candidate) {
        long rowId = number(candidate, "id").longValue();
        String eventId = String.valueOf(candidate.get("event_id"));
        String eventType = candidate.get("event_type") != null
                ? String.valueOf(candidate.get("event_type"))
                : "tour.gallery.detach.requested.v1";
        String tourId = String.valueOf(candidate.get("aggregate_id"));
        String previousStatus = String.valueOf(candidate.get("status"));
        LocalDateTime availableAt = localDateTime(candidate.get("available_at"));

        int claimed = jdbc.update("""
                        UPDATE tour_outbox
                        SET status = 'PROCESSING', available_at = ?,
                            attempts = attempts + 1
                        WHERE id = ? AND status = ? AND available_at = ?
                        """,
                Timestamp.valueOf(databaseNow().plusSeconds(LEASE_SECONDS)), rowId,
                previousStatus, Timestamp.valueOf(availableAt));
        if (claimed != 1) return;

        int attempt = number(jdbc.queryForObject(
                "SELECT attempts FROM tour_outbox WHERE id = ?", Integer.class, rowId)).intValue();
        try {
            if ("tour.gallery.detach.requested.v1".equals(eventType)) {
                fileService.detachTourGallery(tourId, eventId);
            } else {
                publishToRabbit(candidate, eventId, eventType);
            }
            jdbc.update("""
                            UPDATE tour_outbox
                            SET status = 'PUBLISHED', published_at = NOW(6), last_error = NULL
                            WHERE id = ? AND status = 'PROCESSING'
                            """, rowId);
        } catch (RuntimeException deliveryFailure) {
            recordFailure(rowId, attempt, deliveryFailure);
        }
    }

    private void publishToRabbit(Map<String, Object> candidate, String eventId, String eventType) {
        if (rabbitTemplate == null) {
            throw new IllegalStateException("RabbitTemplate unavailable for " + eventType);
        }
        try {
            String payload = String.valueOf(candidate.get("payload"));
            JsonNode json = objectMapper.readTree(payload);
            String aggregateType = String.valueOf(candidate.getOrDefault("aggregate_type", "DEPARTURE"));
            String aggregateId = String.valueOf(candidate.getOrDefault("aggregate_id", eventId));
            String correlationId = json.path("correlationId").asText(eventId);

            MessageProperties props = new MessageProperties();
            props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            props.setContentEncoding(StandardCharsets.UTF_8.name());
            props.setMessageId(eventId);
            props.setType(eventType);
            props.setHeader("source-service", "catalog-service");
            props.setHeader("aggregate_type", aggregateType);
            props.setHeader("aggregate_id", aggregateId);
            props.setHeader("correlation_id", correlationId);

            Message message = new Message(payload.getBytes(StandardCharsets.UTF_8), props);
            CorrelationData correlation = new CorrelationData(eventId);
            rabbitTemplate.send(RabbitMQConfig.EVENT_EXCHANGE, eventType, message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (confirm == null || !confirm.isAck()) {
                throw new IllegalStateException("RabbitMQ publisher NACK for " + eventType + ": " + eventId);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw ex instanceof RuntimeException re ? re : new IllegalStateException("RabbitMQ publish failed", ex);
        }
    }

    private void recordFailure(long rowId, int attempt, RuntimeException failure) {
        boolean exhausted = attempt >= MAX_ATTEMPTS;
        long retryDelaySeconds = Math.min(300L, 1L << Math.min(attempt, 8));
        String nextStatus = exhausted ? "DEAD_LETTER" : "PENDING";
        jdbc.update("""
                        UPDATE tour_outbox
                        SET status = ?, available_at = ?, last_error = ?
                        WHERE id = ? AND status = 'PROCESSING'
                        """, nextStatus, Timestamp.valueOf(databaseNow().plusSeconds(retryDelaySeconds)),
                failure.getClass().getSimpleName(), rowId);
        log.warn("Tour outbox delivery failed event row {}; attempt {}; status {}",
                rowId, attempt, nextStatus);
    }

    private static Number number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value instanceof Number number) return number;
        throw new IllegalStateException("Invalid Tour outbox row");
    }

    private static Number number(Object value) {
        if (value instanceof Number number) return number;
        throw new IllegalStateException("Invalid Tour outbox attempt count");
    }

    private static LocalDateTime localDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) return dateTime;
        if (value instanceof Timestamp timestamp) return timestamp.toLocalDateTime();
        throw new IllegalStateException("Invalid Tour outbox availability timestamp");
    }

    private LocalDateTime databaseNow() {
        return jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", LocalDateTime.class);
    }
}
