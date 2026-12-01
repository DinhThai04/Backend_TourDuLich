package com.sgutour.catalog.tour.controller;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import com.sgutour.catalog.common.exception.CatalogExceptionHandler;
import com.sgutour.catalog.tour.advice.AdviceLocations;
import com.sgutour.catalog.tour.dto.internal.InternalDepartureBatchRequest;
import com.sgutour.catalog.tour.repository.TourDepartureRepository;
import com.sgutour.catalog.tour.service.DepartureCapacityReader;
import com.sgutour.catalog.tour.service.InternalDepartureService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = InternalTourDepartureController.class)
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class, CatalogExceptionHandler.class})
class InternalDepartureBatchTest {

    private static final String PATH = "/tour/internal/tour/departures/batch";
    private static final String TOUR_KEY = "test-tour-internal-key-012345678901234567890123456789";

    @Autowired MockMvc mvc;
    @MockBean CustomJwtDecoder decoder;
    @MockBean InternalDepartureService internalDepartureService;

    @Test
    void batchEndpointRequiresInternalTourKeyAndReturnsPayload() throws Exception {
        when(internalDepartureService.getDeparturesBatch(any())).thenReturn(ResponseEntity.ok(List.of(
                Map.of("departureId", 101, "tourId", 10, "tourName", "Đà Lạt 3N2Đ", "tourCode", "DL-001", "status", "OPEN")
        )));

        mvc.perform(post(PATH).contentType("application/json").content("{\"departureIds\":[101]}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post(PATH).contentType("application/json").content("{\"departureIds\":[101]}")
                        .header("X-Internal-Tour-Key", TOUR_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].departureId").value(101))
                .andExpect(jsonPath("$[0].tourName").value("Đà Lạt 3N2Đ"))
                .andExpect(jsonPath("$[0].status").value("OPEN"));
    }

    @Test
    void batchServiceEnforcesMax100LimitAndHydratesSummaryWithPrimaryMeetingPointAndVehicle() {
        var ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:batch_dep_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE", "sa", "", true);
        try {
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("""
                    CREATE TABLE location (
                      id INT PRIMARY KEY,
                      city VARCHAR(120)
                    );
                    CREATE TABLE vehicles (
                      id VARCHAR(64) PRIMARY KEY,
                      vehicle_type VARCHAR(120) NOT NULL,
                      capacity INT
                    );
                    CREATE TABLE tour (
                      id INT PRIMARY KEY,
                      tour_title VARCHAR(255),
                      destination_id INT,
                      vehicle_id VARCHAR(64)
                    );
                    CREATE TABLE tour_departure (
                      id INT PRIMARY KEY,
                      tour_id INT NOT NULL,
                      tour_code VARCHAR(100),
                      departure_date TIMESTAMP,
                      return_date TIMESTAMP,
                      operational_status VARCHAR(20),
                      capacity INT,
                      available_seats SMALLINT,
                      operating_vehicle_id VARCHAR(64)
                    );
                    CREATE TABLE departure_meeting_point (
                      departure_id INT PRIMARY KEY,
                      address VARCHAR(300),
                      landmark VARCHAR(300),
                      arrival_time VARCHAR(20),
                      directions_url VARCHAR(1000),
                      revision_key CHAR(36)
                    );
                    CREATE TABLE departure_extra_meeting_point (
                      departure_id INT NOT NULL,
                      stop_order INT NOT NULL,
                      address VARCHAR(300),
                      landmark VARCHAR(300),
                      arrival_time VARCHAR(20),
                      directions_url VARCHAR(1000),
                      revision_key CHAR(36),
                      PRIMARY KEY (departure_id, stop_order)
                    );
                    """);

            jdbc.update("INSERT INTO location(id, city) VALUES (1, 'Đà Lạt')");
            jdbc.update("INSERT INTO vehicles(id, vehicle_type, capacity) VALUES ('VH-45', 'Xe giường nằm 45 chỗ', 45)");
            jdbc.update("INSERT INTO vehicles(id, vehicle_type, capacity) VALUES ('VH-29', 'Xe 29 chỗ', 29)");
            jdbc.update("INSERT INTO tour(id, tour_title, destination_id, vehicle_id) VALUES (10, 'Tour Đà Lạt 3N2Đ', 1, 'VH-29')");
            jdbc.update("""
                    INSERT INTO tour_departure(id, tour_id, tour_code, departure_date, return_date, operational_status, capacity, available_seats, operating_vehicle_id)
                    VALUES (101, 10, 'DL-101', '2026-12-10 06:00:00', '2026-12-12 18:00:00', 'OPEN', 45, 12, 'VH-45')
                    """);
            jdbc.update("""
                    INSERT INTO tour_departure(id, tour_id, tour_code, departure_date, return_date, operational_status, capacity, available_seats, operating_vehicle_id)
                    VALUES (102, 10, 'DL-102', '2026-12-15 06:30:00', '2026-12-17 19:00:00', 'DRAFT', 29, 29, NULL)
                    """);
            jdbc.update("""
                    INSERT INTO departure_meeting_point(departure_id, address, landmark, arrival_time, directions_url, revision_key)
                    VALUES (101, '273 An Dương Vương, Q.5', 'Cổng chính ĐH SGU', '05:30:00', 'https://maps.google.com/?q=sgu', 'rev-primary-101')
                    """);
            jdbc.update("""
                    INSERT INTO departure_extra_meeting_point(departure_id, stop_order, address, landmark, arrival_time, directions_url, revision_key)
                    VALUES (101, 2, 'Ngã tư Hàng Xanh', 'Trạm xăng Comeco', '06:00:00', 'https://maps.google.com/?q=hx', 'rev-extra-101')
                    """);

            var service = new InternalDepartureService(
                    mock(TourDepartureRepository.class),
                    mock(DepartureCapacityReader.class),
                    jdbc,
                    mock(AdviceLocations.class));

            // >100 IDs rejected with 400
            List<Integer> tooMany = IntStream.rangeClosed(1, 101).boxed().toList();
            ResponseStatusException badReq = assertThrows(ResponseStatusException.class,
                    () -> service.getDeparturesBatch(new InternalDepartureBatchRequest(tooMany)));
            assertEquals(HttpStatus.BAD_REQUEST, badReq.getStatusCode());

            // Empty list returns []
            assertEquals(List.of(), service.getDeparturesBatch(new InternalDepartureBatchRequest(List.of())).getBody());

            // Batch hydrates in requested order, deduplicates, skips missing 999
            var response = service.getDeparturesBatch(new InternalDepartureBatchRequest(List.of(102, 999, 101, 101)));
            assertEquals(HttpStatus.OK, response.getStatusCode());
            var items = response.getBody();
            assertNotNull(items);
            assertEquals(2, items.size());

            // First item: 102 (falls back to tour.vehicle_id = VH-29, no meeting point)
            var dep102 = items.get(0);
            assertEquals(102, dep102.get("departureId"));
            assertEquals("DL-102", dep102.get("tourCode"));
            assertEquals("DRAFT", dep102.get("status"));
            assertEquals("VH-29", dep102.get("vehicleId"));
            assertEquals("Xe 29 chỗ", dep102.get("vehicleType"));
            assertEquals(29, dep102.get("vehicleCapacity"));
            assertNull(dep102.get("primaryMeetingPoint"));

            // Second item: 101 (operating_vehicle_id = VH-45, 2 meeting points)
            var dep101 = items.get(1);
            assertEquals(101, dep101.get("departureId"));
            assertEquals(10, dep101.get("tourId"));
            assertEquals("Tour Đà Lạt 3N2Đ", dep101.get("tourName"));
            assertEquals("2026-12-10T06:00", dep101.get("startAt"));
            assertEquals("2026-12-12T18:00", dep101.get("endAt"));
            assertEquals("OPEN", dep101.get("status"));
            assertEquals("Đà Lạt", dep101.get("destinationCity"));
            assertEquals("VH-45", dep101.get("vehicleId"));
            assertEquals("Xe giường nằm 45 chỗ", dep101.get("vehicleType"));

            @SuppressWarnings("unchecked")
            var primary = (Map<String, Object>) dep101.get("primaryMeetingPoint");
            assertNotNull(primary);
            assertEquals("273 An Dương Vương, Q.5", primary.get("address"));
            assertEquals("Cổng chính ĐH SGU", primary.get("landmark"));
            assertEquals("05:30", primary.get("gatherTime"));
            assertEquals("https://maps.google.com/?q=sgu", primary.get("mapsUrl"));
            assertEquals("rev-primary-101", primary.get("revisionKey"));

            @SuppressWarnings("unchecked")
            var stops = (List<Map<String, Object>>) dep101.get("meetingPoints");
            assertEquals(2, stops.size());
        } finally {
            ds.destroy();
        }
    }
}
