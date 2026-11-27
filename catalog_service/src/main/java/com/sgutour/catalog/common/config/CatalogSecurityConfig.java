package com.sgutour.catalog.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@Import({CatalogInternalSecurityProperties.class, InternalCatalogAuthFilter.class})
public class CatalogSecurityConfig {

    private final CustomJwtDecoder customJwtDecoder;
    private final InternalCatalogAuthFilter internalCatalogAuthFilter;

    public CatalogSecurityConfig(CustomJwtDecoder customJwtDecoder,
                                 InternalCatalogAuthFilter internalCatalogAuthFilter) {
        this.customJwtDecoder = customJwtDecoder;
        this.internalCatalogAuthFilter = internalCatalogAuthFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity httpSecurity) throws Exception {
        httpSecurity.authorizeHttpRequests(request -> request
                .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus").permitAll()
                .requestMatchers("/tour/internal/**", "/pricing/internal/**", "/file/internal/**", "/search/internal/**").permitAll()
                // Advice public endpoints
                .requestMatchers(HttpMethod.POST, "/tour/advice/search").permitAll()
                .requestMatchers(HttpMethod.GET, "/tour/advice/locations").permitAll()
                // Tour departure specific rules BEFORE public wildcards
                .requestMatchers(HttpMethod.GET, "/tour/tour-departures/*/capacity").authenticated()
                .requestMatchers(HttpMethod.GET, "/tour/tour-departures/*/meeting-point", "/tour/tour-departures/*/meeting-point/options").permitAll()
                .requestMatchers(HttpMethod.GET, "/tour/tour-departures/upcoming")
                .hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_GET_LIST")
                .requestMatchers(HttpMethod.GET, "/tour/tour-departures/tour/*/all")
                .hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_GET_LIST", "PERM:SHOP_CHANGE_CREATE")
                // Tour public GETs
                .requestMatchers(HttpMethod.GET,
                        "/tour/tours/list",
                        "/tour/tours/random-3",
                        "/tour/tours/search",
                        "/tour/tours/search-snapshot",
                        "/tour/tours/{id:[0-9]+}",
                        "/tour/vehicles/list",
                        "/tour/locations/all",
                        "/tour/locations/departures",
                        "/tour/locations/destinations",
                        "/tour/locations/departures/search",
                        "/tour/locations/destinations/search",
                        "/tour/locations/destinations/attractive",
                        "/tour/tour-departures/tour/{tourId:[0-9]+}",
                        "/tour/tour-departures/{id:[0-9]+}",
                        "/tour/itineraries/tour/{tourId:[0-9]+}")
                .permitAll()
                // Tour mutations
                .requestMatchers(HttpMethod.POST, "/tour/tours/*/images").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOURS_UPDATE")
                .requestMatchers(HttpMethod.POST, "/tour/tours", "/tour/tours/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOURS_CREATE")
                .requestMatchers(HttpMethod.PUT, "/tour/tours", "/tour/tours/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOURS_UPDATE")
                .requestMatchers(HttpMethod.DELETE, "/tour/tours", "/tour/tours/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOURS_DELETE")
                .requestMatchers(HttpMethod.POST, "/tour/tour-departures/*/open").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_UPDATE")
                .requestMatchers(HttpMethod.POST, "/tour/tour-departures", "/tour/tour-departures/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_CREATE")
                .requestMatchers(HttpMethod.PUT, "/tour/tour-departures", "/tour/tour-departures/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:TOUR_DEPARTURES_UPDATE")
                .requestMatchers(HttpMethod.POST, "/tour/locations", "/tour/locations/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:LOCATIONS_CREATE")
                .requestMatchers(HttpMethod.PUT, "/tour/locations", "/tour/locations/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:LOCATIONS_UPDATE")
                .requestMatchers(HttpMethod.POST, "/tour/itineraries", "/tour/itineraries/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:ITINERARIES_CREATE")
                .requestMatchers(HttpMethod.PUT, "/tour/itineraries", "/tour/itineraries/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:ITINERARIES_UPDATE")
                .requestMatchers(HttpMethod.DELETE, "/tour/itineraries", "/tour/itineraries/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:ITINERARIES_DELETE")
                .requestMatchers(HttpMethod.POST, "/tour/vehicles", "/tour/vehicles/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:VEHICLES_CREATE")
                .requestMatchers(HttpMethod.PUT, "/tour/vehicles", "/tour/vehicles/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:VEHICLES_UPDATE")
                // Pricing rules
                .requestMatchers(HttpMethod.GET, "/pricing/prices/{id:[0-9]+}", "/pricing/prices/batch").permitAll()
                .requestMatchers(HttpMethod.POST, "/pricing/prices/batch").permitAll()
                .requestMatchers(HttpMethod.GET, "/pricing/prices").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:PRICE_GET_LIST")
                .requestMatchers(HttpMethod.POST, "/pricing/prices").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:PRICE_CREATE")
                .requestMatchers(HttpMethod.PUT, "/pricing/prices/**").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:PRICE_UPDATE")
                // File rules
                .requestMatchers(HttpMethod.GET, "/file/media/download/**", "/file/owner/**", "/file/media/tours").permitAll()
                // Search rules
                .requestMatchers(HttpMethod.GET, "/search/tours", "/search/tours/search").permitAll()
                .requestMatchers(HttpMethod.POST, "/search/tours/sync").hasAnyAuthority("SGU_SUPER_ADMIN", "PERM:SEARCH_SYNC")
                .requestMatchers(HttpMethod.POST, "/search/tours").denyAll()
                .anyRequest()
                .authenticated());

        httpSecurity.oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwtConfigurer -> jwtConfigurer
                        .decoder(customJwtDecoder)
                        .jwtAuthenticationConverter(jwtAuthenticationConverter()))
                .authenticationEntryPoint(new JwtAuthenticationEntryPoint()));
        httpSecurity.csrf(AbstractHttpConfigurer::disable);
        httpSecurity.addFilterBefore(internalCatalogAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return httpSecurity.build();
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter jwtGrantedAuthoritiesConverter = new JwtGrantedAuthoritiesConverter();
        jwtGrantedAuthoritiesConverter.setAuthorityPrefix("");

        JwtAuthenticationConverter jwtAuthenticationConverter = new JwtAuthenticationConverter();
        jwtAuthenticationConverter.setJwtGrantedAuthoritiesConverter(jwtGrantedAuthoritiesConverter);

        return jwtAuthenticationConverter;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }
}
