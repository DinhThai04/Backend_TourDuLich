package com.sgutour.catalog.common.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class InternalCatalogAuthFilter extends OncePerRequestFilter {

    private final CatalogInternalSecurityProperties properties;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        String principal;
        String legacyHeader;
        String legacyExpected;

        if (path.startsWith("/tour/internal/tour/")) {
            principal = "internal-tour-service";
            legacyHeader = "X-Internal-Tour-Key";
            legacyExpected = properties.getTourInternalKey();
        } else if (path.startsWith("/pricing/internal/pricing/")) {
            principal = "internal-pricing-service";
            legacyHeader = "X-Internal-Pricing-Key";
            legacyExpected = properties.getPricingInternalKey();
        } else if (path.startsWith("/file/internal/file/")) {
            principal = "internal-file-service";
            legacyHeader = "X-Internal-File-Key";
            legacyExpected = properties.getFileInternalKey();
        } else if (path.startsWith("/search/internal/search/")) {
            principal = "internal-search-service";
            legacyHeader = "X-Internal-Search-Key";
            legacyExpected = properties.getSearchInternalKey();
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        String unifiedSupplied = request.getHeader("X-Internal-Api-Key");
        String legacySupplied = request.getHeader(legacyHeader);
        boolean authorized = constantTimeEquals(unifiedSupplied, properties.getApiKey())
                || constantTimeEquals(legacySupplied, legacyExpected)
                || constantTimeEquals(unifiedSupplied, legacyExpected);

        if (!authorized) {
            log.warn("Invalid or missing internal key for path: {}", path);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"error\":\"Unauthorized\",\"message\":\"Invalid internal API key\"}");
            return;
        }

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_INTERNAL-service"))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        filterChain.doFilter(request, response);
    }

    private static boolean constantTimeEquals(String supplied, String expected) {
        if (supplied == null || supplied.isBlank() || expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
