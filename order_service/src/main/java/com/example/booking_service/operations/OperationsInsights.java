package com.example.booking_service.operations;

import com.example.booking_service.change.ChangeLedger;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.NotificationInternalClient;
import com.example.booking_service.repository.httpclient.PaymentInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OperationsInsights {
	public record AuditPage(List<Map<String, Object>> items, boolean hasNext, long total) {}
	public record Review(LocalDateTime checkedAt, List<Map<String, Object>> items) {}
	private final JdbcTemplate jdbc;
	private final BookingAccess access;
	private final Clock clock;
	private final ReportingOperationsClient reportingClient;
	private final TourInternalClient tourClient;
	private final NotificationInternalClient notificationClient;
	private final PaymentInternalClient paymentClient;
	private final InvoiceInternalClient invoiceClient;
	private volatile Review lastReview;

	public OperationsInsights(JdbcTemplate jdbc, BookingAccess access, Clock clock,
							  ReportingOperationsClient reportingClient, TourInternalClient tourClient,
							  NotificationInternalClient notificationClient, PaymentInternalClient paymentClient,
							  InvoiceInternalClient invoiceClient) {
		this.jdbc = jdbc;
		this.access = access;
		this.clock = clock;
		this.reportingClient = reportingClient;
		this.tourClient = tourClient;
		this.notificationClient = notificationClient;
		this.paymentClient = paymentClient;
		this.invoiceClient = invoiceClient;
	}

	public Map<String, Object> report(LocalDate from, LocalDate through, Integer tourId, String region) {
		require("BOOKINGS_GET_ALL");
		require("INVOICES_GET_ALL");
		return new OperationsReport(jdbc, tourClient, paymentClient, clock).read(from, through, tourId, region);
	}

	public List<Map<String, Object>> recentBookings() {
		require("BOOKINGS_GET_ALL");
		return jdbc.queryForList("""
                WITH recent_bookings AS (
                    SELECT id, account_id, tour_departure_id, status, created_at
                    FROM booking ORDER BY created_at DESC, id DESC LIMIT 4
                )
				SELECT b.id AS id, b.account_id AS accountId, b.tour_departure_id AS departureId,
				       b.status AS status, r.status AS reservationStatus, i.status AS invoiceStatus,
				       COALESCE(s.total_amount, i.total_booking_tour_expense) AS totalAmount,
                       c.passengerCount, c.adultCount, c.childCount, c.toddlerCount, c.infantCount
				FROM recent_bookings b LEFT JOIN booking_reservation r ON r.booking_id=b.id
				LEFT JOIN booking_price_snapshot s ON s.booking_id=b.id
				LEFT JOIN invoice i ON i.booking_id=b.id AND ?
                LEFT JOIN (
                    SELECT booking_id, COUNT(*) AS passengerCount,
                           SUM(CASE WHEN booking_type = 'ADULT' THEN 1 ELSE 0 END) AS adultCount, SUM(CASE WHEN booking_type = 'CHILD' THEN 1 ELSE 0 END) AS childCount,
                           SUM(CASE WHEN booking_type = 'TODDLER' THEN 1 ELSE 0 END) AS toddlerCount, SUM(CASE WHEN booking_type = 'INFANT' THEN 1 ELSE 0 END) AS infantCount
                    FROM customer JOIN recent_bookings b ON b.id = customer.booking_id GROUP BY booking_id
                ) c ON c.booking_id=b.id
				ORDER BY b.created_at DESC, b.id DESC
				""", access.can("INVOICES_GET_ALL"));
	}

	public List<Map<String, Object>> invoiceTransactions(int bookingId) {
		require("INVOICES_GET_ALL");
		try {
			if (invoiceClient.getInvoiceByBookingId(bookingId) == null) {
				throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hóa đơn");
			}
			return paymentClient.invoiceTransactions(bookingId);
		} catch (feign.FeignException.NotFound e) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hóa đơn", e);
		}
	}

	public List<Map<String, Object>> delivery(int bookingId) {
		require("BOOKINGS_GET_ALL");
		var rows = notificationClient.getDeliveries(bookingId);
		return wallClock(rows, "scheduled_at", "sent_at", "updated_at");
	}

	public void retryDelivery(int bookingId, long id, boolean confirmUncertain) {
		if (!access.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền quản trị để gửi lại");
		try {
			notificationClient.retryMail(bookingId, id, confirmUncertain);
		} catch (feign.FeignException.Conflict conflict) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Email không còn đủ điều kiện để gửi lại hoặc cần xác nhận kết quả gửi trước");
		}
	}

	public AuditPage audit(int page, int size) {
		if (!access.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cần quyền quản trị để xem nhật ký");
		if (page < 0 || page > 10000 || size < 1 || size > 100) throw new IllegalArgumentException("Trang nhật ký không hợp lệ");
		if (reportingClient.available()) return reportingClient.audit(page, size);
		var rows = jdbc.queryForList("""
				SELECT id,entity_type AS entityType,entity_id AS entityId,actor_id AS actorId,action,
					before_json AS beforeValue,after_json AS afterValue,created_at AS occurredAt
				FROM operation_audit ORDER BY id DESC LIMIT ? OFFSET ?
				""", size, (long) page * size);
		Long total = jdbc.queryForObject("SELECT COUNT(*) FROM operation_audit", Long.class);
		return new AuditPage(wallClock(rows, "occurredAt"), total != null && total > ((long) page + 1) * size, total == null ? 0 : total);
	}

	private static List<Map<String, Object>> wallClock(List<Map<String, Object>> rows, String... fields) {
		for (var row : rows) {
			for (var field : fields) {
				if (row.get(field) instanceof java.sql.Timestamp time)
					row.put(field, time.toLocalDateTime().toString());
			}
		}
		return rows;
	}

	@Transactional(readOnly = true, timeout = 5)
	public Review integrity() {
		require("BOOKINGS_GET_ALL");
		var current = lastReview;
		if (current != null) return current;
		return scheduledReview();
	}

	@Transactional(readOnly = true, timeout = 5)
	public Review rescan() {
		require("BOOKINGS_GET_ALL");
		return scheduledReview();
	}

	@Scheduled(initialDelayString = "${app.operations.review-delay-ms:300000}",
			   fixedDelayString = "${app.operations.review-delay-ms:300000}")
	@SchedulerLock(name = "order_operations_insights_review", lockAtMostFor = "PT4M", lockAtLeastFor = "PT10S")
	@Transactional(readOnly = true, timeout = 5)
	public synchronized Review scheduledReview() {
		var checkedAt = LocalDateTime.now(clock);
		if (lastReview != null && lastReview.checkedAt().isAfter(checkedAt.minusSeconds(30))) return lastReview;
		
		// Get recent bookings
		var recentRows = jdbc.queryForList("""
			SELECT id,tour_departure_id,status FROM booking ORDER BY id DESC LIMIT 200
			""");
		
		var items = new java.util.ArrayList<Map<String, Object>>();
		for (var row : recentRows) {
			String status = (String) row.get("status");
			if (!List.of("CONFIRMED", "PENDING_PAYMENT").contains(status)) continue;
			
			Integer departureId = (Integer) row.get("tour_departure_id");
			if (departureId == null) {
				items.add(Map.of(
					"booking_id", row.get("id"),
					"booking_status", status,
					"issue", "MISSING_DEPARTURE"
				));
				continue;
			}
			
			// Get departure info via Tour internal API
			Map<String, Object> departure;
			try {
				departure = tourClient.getDeparture(departureId);
			} catch (Exception e) {
				items.add(Map.of(
					"booking_id", row.get("id"),
					"tour_departure_id", departureId,
					"booking_status", status,
					"issue", "MISSING_DEPARTURE"
				));
				continue;
			}
			if (departure == null || departure.isEmpty()) {
				items.add(Map.of(
					"booking_id", row.get("id"),
					"tour_departure_id", departureId,
					"booking_status", status,
					"issue", "MISSING_DEPARTURE"
				));
				continue;
			}
			
			String operationalStatus = (String) departure.get("operational_status");
			if (operationalStatus == null) operationalStatus = "OPEN";
			
			// Get reservation info
			var reservationRows = jdbc.queryForList("""
				SELECT status,expires_at FROM booking_reservation WHERE booking_id=?
				""", row.get("id"));
			String reservationStatus = null;
			LocalDateTime expiresAt = null;
			if (!reservationRows.isEmpty()) {
				reservationStatus = (String) reservationRows.getFirst().get("status");
				Object exp = reservationRows.getFirst().get("expires_at");
				expiresAt = ChangeLedger.date(exp);
			}
			
			// Check payment/invoice via internal APIs
			Integer bookingId = ((Number) row.get("id")).intValue();
			boolean paidPayment = false;
			boolean openReconciliation = false;
			boolean inFlight = false;
			try {
				Map<String, Object> payEv = paymentClient.getBookingPaymentEvidence(bookingId);
				if (payEv != null) {
					paidPayment = Boolean.TRUE.equals(payEv.get("paidPayment"));
					openReconciliation = Boolean.TRUE.equals(payEv.get("openReconciliation"));
					inFlight = Boolean.TRUE.equals(payEv.get("inFlight"));
				}
			} catch (Exception ignored) {
				// If payment service unavailable, skip false-positive integrity alerts for this booking
				continue;
			}
			boolean paidInvoice = false;
			try {
				Map<String, Object> inv = invoiceClient.getInvoiceByBookingId(bookingId);
				paidInvoice = inv != null && "PAID".equals(inv.get("status"));
			} catch (feign.FeignException.NotFound ignored) {
				paidInvoice = false;
			} catch (Exception ignored) {
				continue;
			}

			String issue = null;
			if ("PAID".equals(reservationStatus) || paidPayment) {
				if (!paidInvoice) issue = "MISSING_PAID_INVOICE";
			}
			if (paidInvoice && !paidPayment) issue = "MISSING_PAID_PAYMENT";

			if (("HELD".equals(reservationStatus) || "CHECKOUT".equals(reservationStatus)) && expiresAt != null) {
				if (expiresAt.isBefore(checkedAt.minusMinutes(10))
						&& "OPEN".equals(operationalStatus) && !paidPayment && !paidInvoice
						&& !openReconciliation && !inFlight) {
					issue = "OVERDUE_HOLD";
				}
			}
			
			if (issue != null) {
				items.add(Map.of(
					"booking_id", row.get("id"),
					"tour_departure_id", departureId,
					"booking_status", status,
					"issue", issue
				));
			}
		}
		
		lastReview = new Review(checkedAt, items);
		return lastReview;
	}

	private void require(String permission) {
		if (!access.can(permission)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn chưa có quyền xem mục này");
	}
}