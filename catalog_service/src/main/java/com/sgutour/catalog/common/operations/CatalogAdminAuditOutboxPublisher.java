package com.sgutour.catalog.common.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.common.config.RabbitMQConfig;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Relays committed administrative audit events from tour_outbox & pricing_outbox to sgu.events (or HTTP fallback). */
@Component
@Slf4j
@ConditionalOnProperty(name = "app.audit.outbox.enabled", havingValue = "true")
public class CatalogAdminAuditOutboxPublisher {
    private static final int BATCH_SIZE = 25;
    private static final int LEASE_SECONDS = 120;
    private static final int MAX_ATTEMPTS = 12;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final RabbitTemplate rabbitTemplate;
    private final RestClient reporting = reportingClient();

    @Value("${REPORTING_INTERNAL_KEY:}")
    private String reportingKey;

    @Value("${REPORTING_BASE_URL:http://order-service:8081/reporting}")
    private String reportingUrl;

    @Value("${app.audit.outbox.delivery:rabbit}")
    private String deliveryMode = "rabbit";

    @Autowired
    public CatalogAdminAuditOutboxPublisher(JdbcTemplate jdbc,
                                            ObjectMapper objectMapper,
                                            @Autowired(required = false) RabbitTemplate rabbitTemplate) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.rabbitTemplate = rabbitTemplate;
    }

    private static RestClient reportingClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        return RestClient.builder().requestFactory(factory).build();
    }

    @Scheduled(fixedDelayString = "${app.audit.outbox.poll-interval-ms:1000}")
    @SchedulerLock(name = "catalog_audit_outbox_poll", lockAtMostFor = "PT30S", lockAtLeastFor = "PT1S")
    public void publishPendingEvents() {
        publishFromTable("tour_outbox");
        publishFromTable("pricing_outbox");
    }

    void publishFromTable(String table) {
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                SELECT id, event_id, aggregate_type, aggregate_id, payload, status
                FROM %s
                WHERE event_type = 'admin.audit.v1'
                  AND status IN ('PENDING', 'PROCESSING')
                  AND available_at <= CURRENT_TIMESTAMP(6)
                ORDER BY id
                LIMIT ?
                """.formatted(table), BATCH_SIZE);

        candidates.forEach(row -> deliverIfClaimed(table, row));
    }

    private void deliverIfClaimed(String table, Map<String, Object> candidate) {
        long rowId = number(candidate, "id").longValue();
        String previousStatus = String.valueOf(candidate.get("status"));

        int claimed = jdbc.update("""
                        UPDATE %s
                        SET status = 'PROCESSING', available_at = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)),
                            attempts = attempts + 1
                        WHERE id = ? AND status = ? AND available_at <= CURRENT_TIMESTAMP(6)
                        """.formatted(table),
                LEASE_SECONDS, rowId, previousStatus);
        if (claimed != 1) return;

        int attempt = number(jdbc.queryForObject(
                "SELECT attempts FROM " + table + " WHERE id = ?", Integer.class, rowId)).intValue();
        try {
            String payload = String.valueOf(candidate.get("payload"));
            if ("http".equalsIgnoreCase(deliveryMode) || rabbitTemplate == null) {
                reporting.post().uri(reportingUrl + "/internal/reports/admin-audit/events")
                        .header("X-Internal-Reporting-Key", reportingKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
            } else {
                sendRabbit(candidate, payload);
            }
            jdbc.update("""
                            UPDATE %s
                            SET status = 'PUBLISHED', published_at = NOW(6), last_error = NULL
                            WHERE id = ? AND status = 'PROCESSING'
                            """.formatted(table), rowId);
        } catch (RuntimeException deliveryFailure) {
            recordFailure(table, rowId, attempt, deliveryFailure);
        }
    }

    private void sendRabbit(Map<String, Object> candidate, String payload) {
        try {
            JsonNode json = objectMapper.readTree(payload);
            String eventId = String.valueOf(candidate.getOrDefault("event_id", json.path("eventId").asText()));
            String aggregateType = String.valueOf(candidate.getOrDefault("aggregate_type", "event"));
            String aggregateId = String.valueOf(candidate.getOrDefault("aggregate_id", eventId));
            String correlationId = json.path("correlationId").asText(eventId);

            MessageProperties props = new MessageProperties();
            props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            props.setContentEncoding(StandardCharsets.UTF_8.name());
            props.setMessageId(eventId);
            props.setType("admin.audit.v1");
            props.setHeader("source-service", "catalog-service");
            props.setHeader("aggregate_type", aggregateType);
            props.setHeader("aggregate_id", aggregateId);
            props.setHeader("correlation_id", correlationId);

            Message message = new Message(payload.getBytes(StandardCharsets.UTF_8), props);
            CorrelationData correlation = new CorrelationData(eventId);
            rabbitTemplate.send(RabbitMQConfig.EVENT_EXCHANGE, "admin.audit.v1", message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (confirm == null || !confirm.isAck()) {
                throw new IllegalStateException("RabbitMQ publisher NACK for admin.audit.v1: " + eventId);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw ex instanceof RuntimeException re ? re : new IllegalStateException("RabbitMQ publish failed", ex);
        }
    }

    private void recordFailure(String table, long rowId, int attempt, RuntimeException failure) {
        boolean exhausted = attempt >= MAX_ATTEMPTS;
        long retryDelaySeconds = Math.min(300L, 1L << Math.min(attempt, 8));
        String nextStatus = exhausted ? "DEAD_LETTER" : "PENDING";
        jdbc.update("""
                        UPDATE %s
                        SET status = ?, available_at = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)), last_error = ?
                        WHERE id = ? AND status = 'PROCESSING'
                        """.formatted(table), nextStatus, retryDelaySeconds,
                failure.getClass().getSimpleName(), rowId);
        log.warn("Administrative audit outbox delivery failed table={} row={}; attempt={}; status={}",
                table, rowId, attempt, nextStatus);
    }

    private static Number number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value instanceof Number number) return number;
        throw new IllegalStateException("Invalid Administrative audit outbox row");
    }

    private static Number number(Object value) {
        if (value instanceof Number number) return number;
        throw new IllegalStateException("Invalid Administrative audit outbox attempt count");
    }
}
