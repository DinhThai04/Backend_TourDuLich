package com.sgutour.order;

import com.example.booking_service.config.CustomJwtDecoder;
import com.example.booking_service.config.JwtAuthenticationEntryPoint;
import com.example.booking_service.notification.InternalMailAuthenticationFilter;
import com.example.notification_service.security.InternalNotificationAuthenticationFilter;
import com.example.reporting_service.security.InternalReportingAuthenticationFilter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
class OrderSecurityConfig {
    @Bean
    @Order(1)
    SecurityFilterChain orderMailDispatch(HttpSecurity http,
            @Value("${app.mail.internal-api-key:}") String key) throws Exception {
        return stateless(http.securityMatcher("/booking/internal/mail/reminders/dispatch"))
                .authorizeHttpRequests(requests -> requests.anyRequest().hasAuthority("INTERNAL_MAIL_DISPATCH"))
                .addFilterBefore(new InternalMailAuthenticationFilter(key), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain orderNotification(HttpSecurity http,
            @Value("${app.notification.internal-key:}") String key) throws Exception {
        return internal(http, new InternalNotificationAuthenticationFilter(key),
                "/notification/internal/notifications/**", "/notification/internal/notification/dlq/**");
    }

    @Bean
    @Order(3)
    SecurityFilterChain orderReporting(HttpSecurity http,
            @Value("${app.reporting.internal-key:}") String key) throws Exception {
        return internal(http, new InternalReportingAuthenticationFilter(key), "/reporting/internal/reports/**");
    }

    @Bean
    @Order(4)
    SecurityFilterChain orderBooking(HttpSecurity http,
            @Value("${app.booking.internal.internal-key}") String key,
            @Value("${app.booking.internal.ticket-mail-key:}") String ticketKey) throws Exception {
        return internal(http, new OrderInternalKeyFilter("booking", "X-Internal-Booking-Key", key, ticketKey),
                "/booking/internal/booking/**");
    }

    @Bean
    @Order(5)
    SecurityFilterChain orderPayment(HttpSecurity http,
            @Value("${app.payment.internal.internal-key}") String key) throws Exception {
        return internal(http, new OrderInternalKeyFilter("payment", "X-Internal-Payment-Key", key, null),
                "/payment/internal/payment/**");
    }

    @Bean
    @Order(6)
    SecurityFilterChain orderInvoice(HttpSecurity http,
            @Value("${app.invoice.internal.internal-key}") String key) throws Exception {
        return internal(http, new OrderInternalKeyFilter("invoice", "X-Internal-Invoice-Key", key, null),
                "/invoice/internal/invoice/**");
    }

    @Bean
    SecurityFilterChain orderPublic(HttpSecurity http, CustomJwtDecoder decoder) throws Exception {
        var authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);

        return stateless(http)
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**",
                                "/actuator/prometheus",
                                "/payment/vnpay/ipn", "/payment/vnpay/bookings/return",
                                "/payment/momo/bookings/return").permitAll()
                        .requestMatchers(HttpMethod.POST, "/payment/momo/ipn").permitAll()
                        .requestMatchers("/booking/internal/**", "/payment/internal/**", "/invoice/internal/**",
                                "/notification/**", "/reporting/**").denyAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(new JwtAuthenticationEntryPoint()))
                .build();
    }

    private static SecurityFilterChain internal(HttpSecurity http, OncePerRequestFilter credentialFilter,
            String... paths) throws Exception {
        return stateless(http.securityMatcher(paths))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .addFilterBefore(credentialFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static HttpSecurity stateless(HttpSecurity http) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    }

    private static final class OrderInternalKeyFilter extends OncePerRequestFilter {
        private static final Pattern TICKET_MAIL =
                Pattern.compile("/booking/internal/booking/bookings/[0-9]+/ticket-mail");
        private final String domain;
        private final String header;
        private final String key;
        private final String ticketKey;

        private OrderInternalKeyFilter(String domain, String header, String key, String ticketKey) {
            this.domain = domain;
            this.header = header;
            this.key = key;
            this.ticketKey = ticketKey;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws ServletException, IOException {
            boolean ticketOnly = "booking".equals(domain) && "GET".equals(request.getMethod())
                    && TICKET_MAIL.matcher(request.getServletPath()).matches();
            String expected = ticketOnly ? ticketKey : key;
            String supplied = request.getHeader(ticketOnly ? "X-Internal-Notification-Key" : header);
            if (expected == null || expected.isBlank() || supplied == null || !MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"Unauthorized\",\"message\":\"Invalid internal API key\"}");
                return;
            }

            var principal = new UsernamePasswordAuthenticationToken("internal-" + domain + "-service", null,
                    List.of(new SimpleGrantedAuthority("ROLE_INTERNAL-service")));
            SecurityContextHolder.getContext().setAuthentication(principal);
            chain.doFilter(request, response);
        }
    }
}
