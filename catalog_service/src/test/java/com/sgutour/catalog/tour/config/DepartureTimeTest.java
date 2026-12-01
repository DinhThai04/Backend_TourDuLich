package com.sgutour.catalog.tour.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DepartureTimeTest {

    record Payload(LocalDateTime departureDate) {}

    @Test
    void convertsOffsetAndUtcTimestampsIntoVietnamWallClockTime() throws Exception {
        var mapper = new ObjectMapper();
        var module = new SimpleModule();
        module.addDeserializer(LocalDateTime.class, new VietnamLocalDateTimeDeserializer());
        mapper.registerModule(module);

        Payload utc = mapper.readValue("{\"departureDate\":\"2026-06-01T00:00:00Z\"}", Payload.class);
        assertEquals(LocalDateTime.of(2026, 6, 1, 7, 0, 0), utc.departureDate());

        Payload local = mapper.readValue("{\"departureDate\":\"2026-06-01T08:30:00\"}", Payload.class);
        assertEquals(LocalDateTime.of(2026, 6, 1, 8, 30, 0), local.departureDate());
    }
}
