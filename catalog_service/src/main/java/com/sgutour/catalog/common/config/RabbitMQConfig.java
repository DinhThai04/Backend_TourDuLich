package com.sgutour.catalog.common.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EVENT_EXCHANGE = "sgu.events";
    public static final String CATALOG_BOOKING_QUEUE = "catalog.booking.events";
    public static final String CATALOG_DLQ = "catalog.events.dlq";

    @Bean
    DirectExchange eventExchange() {
        return new DirectExchange(EVENT_EXCHANGE, true, false);
    }

    @Bean
    Queue catalogBookingQueue() {
        return QueueBuilder.durable(CATALOG_BOOKING_QUEUE)
                .withArgument("x-dead-letter-exchange", "")
                .withArgument("x-dead-letter-routing-key", CATALOG_DLQ)
                .build();
    }

    @Bean
    Queue catalogDLQ() {
        return QueueBuilder.durable(CATALOG_DLQ).build();
    }

    @Bean
    Binding bookingHoldExpiredBinding() {
        return BindingBuilder.bind(catalogBookingQueue())
                .to(eventExchange())
                .with("booking.hold.expired.v1");
    }
}
