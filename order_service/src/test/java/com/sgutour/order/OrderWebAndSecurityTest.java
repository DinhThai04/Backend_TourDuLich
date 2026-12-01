package com.sgutour.order;

import com.example.booking_service.config.CustomJwtDecoder;
import com.example.booking_service.notification.InternalMailController;
import com.example.booking_service.notification.ReminderPlanner;
import com.example.booking_service.operations.AdminAuditController;
import com.example.booking_service.operations.OperationsInsights;
import com.example.booking_service.operations.ReportingOperationsClient;
import com.example.booking_service.reservation.BookingAccess;
import com.example.booking_service.reservation.DepartureManifestController;
import com.example.booking_service.reservation.DepartureManifestService;
import com.example.booking_service.reservation.DepartureReadiness;
import com.example.invoice_service.controller.InternalInvoiceController;
import com.example.invoice_service.repository.InvoiceRepository;
import com.example.notification_service.controller.InternalNotificationController;
import com.example.notification_service.repository.MailOutboxRepository;
import com.example.notification_service.service.MailEnqueueService;
import com.example.payment_service.controller.VnPayController;
import com.example.payment_service.service.VnPayService;
import com.example.reporting_service.consumer.ReportingEventProcessor;
import com.example.reporting_service.controller.InternalReportingController;
import com.example.reporting_service.service.AuditService;
import com.example.reporting_service.service.OperationsReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        classes = OrderWebAndSecurityTest.TestApp.class,
        properties = {
                "app.booking.internal.internal-key=test-booking-key-32-chars-minimum",
                "app.booking.internal.ticket-mail-key=test-notify-key-32-chars-minimum",
                "app.payment.internal.internal-key=test-payment-key-32-chars-minimum",
                "app.invoice.internal.internal-key=test-invoice-key-32-chars-minimum",
                "app.notification.internal-key=test-notify-key-32-chars-minimum",
                "app.reporting.internal-key=test-report-key-32-chars-minimum",
                "app.mail.internal-api-key=test-mail-dispatch-key-32-chars-min",
                "app.ticket.qr-secret=test-qr-secret-key-32-chars-minimum",
                "spring.main.banner-mode=off"
        })
@AutoConfigureMockMvc
class OrderWebAndSecurityTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class,
            RabbitAutoConfiguration.class,
            RedisAutoConfiguration.class,
            MailSenderAutoConfiguration.class
    })
    @Import({
            OrderWebConfig.class,
            OrderSecurityConfig.class,
            OrderExceptionHandlers.Booking.class,
            OrderExceptionHandlers.Payment.class,
            OrderExceptionHandlers.Invoice.class,
            OrderExceptionHandlers.Notification.class,
            OrderExceptionHandlers.Reporting.class,
            OrderExceptionHandlers.Routing.class,
            DepartureManifestController.class,
            AdminAuditController.class,
            InternalMailController.class,
            VnPayController.class,
            InternalInvoiceController.class,
            InternalNotificationController.class,
            InternalReportingController.class
    })
    static class TestApp {
        @Bean
        Clock testClock() {
            return Clock.system(ZoneId.of("Asia/Ho_Chi_Minh"));
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockBean
    private CustomJwtDecoder jwtDecoder;
    @MockBean
    private DepartureManifestService manifestService;
    @MockBean
    private DepartureReadiness departureReadiness;
    @MockBean
    private BookingAccess bookingAccess;
    @MockBean
    private ReportingOperationsClient reportingOperationsClient;
    @MockBean
    private ReminderPlanner reminderPlanner;
    @MockBean
    private VnPayService vnPayService;
    @MockBean
    private InvoiceRepository invoiceRepository;
    @MockBean
    private MailEnqueueService mailEnqueueService;
    @MockBean
    private MailOutboxRepository mailOutboxRepository;
    @MockBean
    private AuditService auditService;
    @MockBean
    private OperationsReportService operationsReportService;
    @MockBean
    private ReportingEventProcessor reportingEventProcessor;

    @Test
    void confirmDepartureEndpointUsesBookingPrefixAndEnvelope() throws Exception {
        var now = LocalDateTime.of(2026, 11, 28, 8, 5);
        when(manifestService.confirmDeparture(eq(42), any(), any())).thenReturn(
                new DepartureManifestService.Manifest(
                        DepartureManifestService.Phase.IN_PROGRESS,
                        null, null, null, List.of(), 7, null, now, 1));

        mvc.perform(post("/booking/operations/departures/42/confirm-departure")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SGU_SUPER_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.phase").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.result.confirmedBy").value(1));
    }

    @Test
    void actionInboxAlertsEndpointUsesBookingPrefixAndEnvelope() throws Exception {
        when(departureReadiness.alerts(0, 20, null, null))
                .thenReturn(new DepartureReadiness.Page(List.of(), 0, false));

        mvc.perform(get("/booking/operations/departures/alerts")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SGU_SUPER_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.total").value(0));
    }

    @Test
    void adminAuditLogsEndpointRequiresAuthAndRoutesUnderBookingPrefix() throws Exception {
        mvc.perform(get("/booking/admin/audit-logs"))
                .andExpect(status().isUnauthorized());

        when(bookingAccess.admin()).thenReturn(true);
        when(reportingOperationsClient.adminAudit(eq(0), eq(20), any()))
                .thenReturn(new OperationsInsights.AuditPage(List.of(), false, 0L));

        mvc.perform(get("/booking/admin/audit-logs")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SGU_SUPER_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.total").value(0));
    }

    @Test
    void vnpayIpnIsPublicWithoutJwt() throws Exception {
        when(vnPayService.handlePaymentReturn(any()))
                .thenThrow(new com.example.payment_service.service.VnPayRejection("97", "Chữ ký VNPay không hợp lệ"));

        mvc.perform(get("/payment/vnpay/ipn"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.RspCode").value("97"));
    }

    @Test
    void internalDomainsEnforceSeparateKeysAndMailDispatchFilter() throws Exception {
        // Invoice internal key isolation
        mvc.perform(get("/invoice/internal/invoice/booking/6"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/invoice/internal/invoice/booking/6")
                        .header("X-Internal-Booking-Key", "test-booking-key-32-chars-minimum"))
                .andExpect(status().isUnauthorized());
        when(invoiceRepository.findByBookingId(6)).thenReturn(Optional.empty());
        mvc.perform(get("/invoice/internal/invoice/booking/6")
                        .header("X-Internal-Invoice-Key", "test-invoice-key-32-chars-minimum"))
                .andExpect(status().isNotFound());

        // Notification internal key isolation
        mvc.perform(get("/notification/internal/notifications/mail/bookings/6"))
                .andExpect(status().isUnauthorized());
        when(mailOutboxRepository.byBooking(6)).thenReturn(List.of());
        mvc.perform(get("/notification/internal/notifications/mail/bookings/6")
                        .header("X-Internal-Notification-Key", "test-notify-key-32-chars-minimum"))
                .andExpect(status().isOk());

        // Reporting internal key isolation
        mvc.perform(get("/reporting/internal/reports/audit"))
                .andExpect(status().isUnauthorized());
        when(auditService.page(0, 20)).thenReturn(Page.empty());
        mvc.perform(get("/reporting/internal/reports/audit")
                        .header("X-Internal-Reporting-Key", "test-report-key-32-chars-minimum"))
                .andExpect(status().isOk());

        // Manual mail reminder dispatch endpoint remains protected by InternalMailAuthenticationFilter
        mvc.perform(post("/booking/internal/mail/reminders/dispatch"))
                .andExpect(status().isUnauthorized());

        when(reminderPlanner.dispatch(any())).thenReturn(
                new ReminderPlanner.Result(true, 0, 0, 0, 0, 0, 0, 0, false, 0));
        mvc.perform(post("/booking/internal/mail/reminders/dispatch")
                        .header("X-Internal-Mail-Key", "test-mail-dispatch-key-32-chars-min")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dryRun\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.dryRun").value(true));
    }

    @Test
    void legacyErrorEnvelopeAppliesToBookingWrongMethodAndUnknownPath() throws Exception {
        mvc.perform(put("/booking/operations/departures/alerts")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SGU_SUPER_ADMIN"))))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(1405));

        mvc.perform(get("/booking/does-not-exist-route")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SGU_SUPER_ADMIN"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1404));
    }
}
