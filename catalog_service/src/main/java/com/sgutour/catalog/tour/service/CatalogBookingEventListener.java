package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.config.RabbitMQConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CatalogBookingEventListener {
    private final CatalogBookingEventProcessor processor;

    @RabbitListener(queues = RabbitMQConfig.CATALOG_BOOKING_QUEUE)
    public void onBookingEvent(Message message) {
        processor.process(message);
    }
}
