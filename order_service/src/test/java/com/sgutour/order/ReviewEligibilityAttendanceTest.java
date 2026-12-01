package com.sgutour.order;

import com.example.booking_service.advice.ReviewEligibilityService;
import com.example.booking_service.repository.httpclient.AuthInternalClient;
import com.example.booking_service.repository.httpclient.InvoiceInternalClient;
import com.example.booking_service.repository.httpclient.PaymentInternalClient;
import com.example.booking_service.repository.httpclient.TourInternalClient;
import com.example.booking_service.reservation.BookingAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 6.3: Verifies ReviewEligibilityService attendance & closeout rules:
 * - RETURNED + completed manifest -> eligible
 * - SEPARATED + completed manifest -> eligible
 * - NO_SHOW -> NOT eligible
 * - UNVERIFIED_RETURN -> NOT eligible
 * - Unclosed departure (completed_at IS NULL) -> NOT eligible
 */
class ReviewEligibilityAttendanceTest {
    private JdbcTemplate jdbc;
    private BookingAccess access;
    private TourInternalClient tours;
    private AuthInternalClient auth;
    private PaymentInternalClient payments;
    private InvoiceInternalClient invoices;
    private ReviewEligibilityService service;

    @BeforeEach
    void setUp() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:review_elig_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        jdbc = new JdbcTemplate(ds);

        jdbc.execute("""
                CREATE TABLE booking (
                    id INT PRIMARY KEY,
                    account_id INT NOT NULL,
                    status VARCHAR(30) NOT NULL,
                    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    tour_departure_id INT NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE customer (
                    id INT PRIMARY KEY,
                    booking_id INT NOT NULL,
                    full_name VARCHAR(255) NOT NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_reservation (
                    booking_id INT PRIMARY KEY,
                    departure_id INT NOT NULL,
                    departure_at TIMESTAMP NULL,
                    status VARCHAR(20) NOT NULL,
                    expires_at TIMESTAMP NULL,
                    reminder_one_at TIMESTAMP NULL,
                    reminder_two_at TIMESTAMP NULL
                )""");
        jdbc.execute("""
                CREATE TABLE booking_change (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    booking_id INT NOT NULL,
                    active_key TINYINT,
                    applied_at TIMESTAMP NULL
                )""");
        jdbc.execute("""
                CREATE TABLE departure_manifest (
                    departure_id INT PRIMARY KEY,
                    completed_at TIMESTAMP NULL
                )""");
        jdbc.execute("""
                CREATE TABLE departure_attendance (
                    departure_id INT NOT NULL,
                    customer_id INT NOT NULL,
                    status VARCHAR(30) NOT NULL,
                    PRIMARY KEY (departure_id, customer_id)
                )""");

        access = mock(BookingAccess.class);
        when(access.accountId()).thenReturn(10);
        tours = mock(TourInternalClient.class);
        auth = mock(AuthInternalClient.class);
        payments = mock(PaymentInternalClient.class);
        invoices = mock(InvoiceInternalClient.class);

        when(tours.getDeparture(50)).thenReturn(Map.of(
                "tour_id", 7,
                "tour_title", "Phu Quoc",
                "departure_date", "2026-11-20T08:00:00"));
        when(auth.getUserById(10L)).thenReturn(Map.of("email", "khach@sgu.edu.vn"));
        when(payments.getBookingPaymentEvidence(1)).thenReturn(Map.of(
                "paidPayment", true, "paidProvider", true, "openReconciliation", false));
        when(payments.getPaymentStatus(1)).thenReturn(Map.of(
                "status", "PAID", "totalBookingTourExpense", new BigDecimal("2000000"),
                "dayOfPay", "2026-11-15T10:00:00"));
        when(invoices.getInvoiceByBookingId(1)).thenReturn(Map.of(
                "status", "PAID", "totalBookingTourExpense", new BigDecimal("2000000"),
                "dayOfPay", "2026-11-15T10:00:05"));

        service = new ReviewEligibilityService(jdbc, access, tours, auth, payments, invoices);
    }

    private void seedBooking(String attendanceStatus, boolean completed) {
        jdbc.update("INSERT INTO booking (id, account_id, status, tour_departure_id) VALUES (1, 10, 'CONFIRMED', 50)");
        jdbc.update("INSERT INTO booking_reservation (booking_id, departure_id, departure_at, status) VALUES (1, 50, '2026-11-20 08:00:00', 'PAID')");
        jdbc.update("INSERT INTO customer VALUES (100, 1, 'Khach A')");
        jdbc.update("INSERT INTO departure_manifest VALUES (50, ?)", completed ? "2026-11-25 18:00:00" : null);
        jdbc.update("INSERT INTO departure_attendance VALUES (50, 100, ?)", attendanceStatus);
    }

    @Test
    void returnedAndClosedIsEligible() {
        seedBooking("RETURNED", true);
        assertThat(service.check(7L).eligible()).isTrue();
    }

    @Test
    void separatedAndClosedIsEligible() {
        seedBooking("SEPARATED", true);
        assertThat(service.check(7L).eligible()).isTrue();
    }

    @Test
    void noShowIsNotEligible() {
        seedBooking("NO_SHOW", true);
        assertThat(service.check(7L).eligible()).isFalse();
    }

    @Test
    void unverifiedReturnIsNotEligible() {
        seedBooking("UNVERIFIED_RETURN", true);
        assertThat(service.check(7L).eligible()).isFalse();
    }

    @Test
    void unclosedDepartureIsNotEligibleEvenWhenReturned() {
        seedBooking("RETURNED", false);
        assertThat(service.check(7L).eligible()).isFalse();
    }
}
