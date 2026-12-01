package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.tour.dto.internal.ReleaseHoldResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:CatalogBookingEventProcessorTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class CatalogBookingEventProcessorTest {

    @Autowired
    JdbcTemplate jdbc;

    @MockBean
    InternalDepartureService internalDepartureService;

    private CatalogBookingEventProcessor processor;

    @BeforeEach
    void setup() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS tour_inbox (
                    consumer VARCHAR(80) NOT NULL,
                    event_id VARCHAR(36) NOT NULL,
                    event_type VARCHAR(120) NOT NULL,
                    received_at TIMESTAMP(6) NOT NULL,
                    processed_at TIMESTAMP(6),
                    PRIMARY KEY (consumer, event_id)
                )
                """);
        processor = new CatalogBookingEventProcessor(jdbc, internalDepartureService, new ObjectMapper());
    }

    @Test
    void processesBookingHoldExpiredEventOnceViaTourInbox() {
        String eventId = UUID.randomUUID().toString();
        String body = """
                {
                  "eventId": "%s",
                  "eventType": "booking.hold.expired.v1",
                  "payload": {
                    "departureId": 15,
                    "seats": 3,
                    "bookingId": 88
                  }
                }
                """.formatted(eventId);
        var props = new MessageProperties();
        props.setMessageId(eventId);
        props.setType("booking.hold.expired.v1");
        var message = new Message(body.getBytes(StandardCharsets.UTF_8), props);

        when(internalDepartureService.releaseHold(15, 3, 88))
                .thenReturn(ResponseEntity.ok(ReleaseHoldResponse.builder().departureId(15).seatsReleased(3).availableSeatsAfterRelease((short) 18).success(true).message("OK").build()));

        assertTrue(processor.process(message));
        assertFalse(processor.process(message));

        verify(internalDepartureService, times(1)).releaseHold(15, 3, 88);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM tour_inbox WHERE event_id = ? AND processed_at IS NOT NULL",
                Integer.class, eventId));
    }

    @Test
    void rejectsInvalidPayloadWithoutCallingService() {
        String eventId = UUID.randomUUID().toString();
        String body = """
                {
                  "eventId": "%s",
                  "eventType": "booking.hold.expired.v1",
                  "payload": { "departureId": 0, "seats": 2 }
                }
                """.formatted(eventId);
        var props = new MessageProperties();
        props.setMessageId(eventId);
        props.setType("booking.hold.expired.v1");
        var message = new Message(body.getBytes(StandardCharsets.UTF_8), props);

        assertThrows(IllegalArgumentException.class, () -> processor.process(message));
        verifyNoInteractions(internalDepartureService);
    }
}
