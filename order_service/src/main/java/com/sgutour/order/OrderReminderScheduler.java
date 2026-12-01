package com.sgutour.order;

import com.example.booking_service.notification.ReminderPlanner;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.UserNotificationService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Replaces the external n8n cron trigger for reminder mail planning & guide reminders.
 * Runs inside order-service under ShedLock so multi-replica deployments never double-scan.
 */
@Component
@ConditionalOnProperty(name = "order.reminders.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class OrderReminderScheduler {
    private static final Logger log = LoggerFactory.getLogger(OrderReminderScheduler.class);
    static final int MAX_PAGES_PER_RUN = 50;

    private final ReminderPlanner planner;
    private final int batchSize;
    private final JdbcTemplate jdbc;
    private final TourInternalClient tours;
    private final UserNotificationService notifications;
    private final Clock clock;

    @Autowired
    public OrderReminderScheduler(
            ReminderPlanner planner,
            @Value("${order.reminders.batch-size:100}") int batchSize,
            @Autowired(required = false) JdbcTemplate jdbc,
            @Autowired(required = false) TourInternalClient tours,
            @Autowired(required = false) UserNotificationService notifications,
            @Autowired(required = false) Clock clock) {
        this.planner = planner;
        this.batchSize = Math.max(1, Math.min(200, batchSize));
        this.jdbc = jdbc;
        this.tours = tours;
        this.notifications = notifications;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public OrderReminderScheduler(ReminderPlanner planner, int batchSize) {
        this(planner, batchSize, null, null, null, Clock.systemDefaultZone());
    }

    @Scheduled(
            fixedDelayString = "${order.reminders.interval-ms:300000}",
            initialDelayString = "${order.reminders.initial-delay-ms:60000}")
    @SchedulerLock(name = "order_reminder_dispatch", lockAtMostFor = "PT4M", lockAtLeastFor = "PT30S")
    public void dispatchReminders() {
        int cursor = 0;
        int totalScanned = 0;
        int totalCreated = 0;
        int totalFailed = 0;

        for (int page = 0; page < MAX_PAGES_PER_RUN; page++) {
            ReminderPlanner.Result result = planner.dispatch(new ReminderPlanner.Request(false, batchSize, cursor));
            totalScanned += result.scanned();
            totalCreated += result.created();
            totalFailed += result.failed();
            if (!result.hasMore() || result.nextCursor() <= cursor) {
                break;
            }
            cursor = result.nextCursor();
        }

        if (totalCreated > 0 || totalFailed > 0) {
            log.info("Order reminder sweep finished: scanned={}, created={}, failed={}",
                    totalScanned, totalCreated, totalFailed);
        }
    }

    /**
     * Phase 3.3: Sends in-app reminders to guides:
     * - T <= 48h unacknowledged (status = ASSIGNED): GUIDE_ACK_REMINDER
     * - T <= 24h acknowledged (status = ACKNOWLEDGED): GUIDE_DEPARTURE_T24H_REMINDER
     */
    @Scheduled(
            fixedDelayString = "${order.reminders.guide-interval-ms:600000}",
            initialDelayString = "${order.reminders.initial-delay-ms:60000}")
    @SchedulerLock(name = "order_guide_reminder_dispatch", lockAtMostFor = "PT4M", lockAtLeastFor = "PT30S")
    public void dispatchGuideReminders() {
        if (jdbc == null || tours == null || notifications == null) return;
        record Row(int departureId, int guideId, String status) {}
        List<Row> rows;
        try {
            rows = jdbc.query("""
                    SELECT a.departure_id, a.guide_account_id, COALESCE(a.status, 'ASSIGNED') AS status
                    FROM departure_guide_assignment a
                    LEFT JOIN departure_manifest m ON m.departure_id = a.departure_id
                    WHERE m.completed_at IS NULL AND COALESCE(a.status, 'ASSIGNED') IN ('ASSIGNED', 'ACKNOWLEDGED')
                    """, (rs, idx) -> new Row(rs.getInt("departure_id"), rs.getInt("guide_account_id"), rs.getString("status")));
        } catch (Exception e) {
            return;
        }
        if (rows.isEmpty()) return;

        var depIds = rows.stream().map(Row::departureId).distinct().toList();
        var startByDep = new java.util.HashMap<Integer, LocalDateTime>();
        for (int offset = 0; offset < depIds.size(); offset += 100) {
            var chunk = depIds.subList(offset, Math.min(depIds.size(), offset + 100));
            try {
                var batch = tours.getDeparturesBatch(Map.of("departureIds", chunk));
                if (batch != null) {
                    for (var item : batch) {
                        Object rawId = item.get("departureId") != null ? item.get("departureId") : item.get("id");
                        if (rawId instanceof Number n) {
                            LocalDateTime start = parseDateTime(
                                    item.get("startAt") != null ? item.get("startAt") : item.get("departure_date"));
                            if (start != null) startByDep.put(n.intValue(), start);
                        }
                    }
                }
            } catch (Exception ignored) { }
        }

        LocalDateTime now = LocalDateTime.now(clock);
        for (var row : rows) {
            LocalDateTime start = startByDep.get(row.departureId());
            if (start == null || !start.isAfter(now)) continue;
            if ("ASSIGNED".equalsIgnoreCase(row.status()) && !start.isAfter(now.plusHours(48))) {
                notifications.notifyOnce(
                        row.guideId(),
                        "GUIDE_ACK_REMINDER",
                        "Nhắc xác nhận nhận chuyến #" + row.departureId(),
                        "Chuyến #" + row.departureId() + " khởi hành trong vòng 48 giờ tới. Vui lòng xác nhận nhận chuyến.",
                        "DEPARTURE",
                        row.departureId(),
                        "/chuyen/" + row.departureId());
            } else if ("ACKNOWLEDGED".equalsIgnoreCase(row.status()) && !start.isAfter(now.plusHours(24))) {
                notifications.notifyOnce(
                        row.guideId(),
                        "GUIDE_DEPARTURE_T24H_REMINDER",
                        "Nhắc khởi hành trong 24h: chuyến #" + row.departureId(),
                        "Chuyến #" + row.departureId() + " sẽ khởi hành trong vòng 24 giờ tới. Kiểm tra danh sách khách và điểm đón.",
                        "DEPARTURE",
                        row.departureId(),
                        "/chuyen/" + row.departureId());
            }
        }
    }

    private static LocalDateTime parseDateTime(Object raw) {
        if (raw == null) return null;
        if (raw instanceof LocalDateTime dt) return dt;
        try {
            String s = String.valueOf(raw).strip();
            if (s.endsWith("Z")) s = s.substring(0, s.length() - 1);
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
