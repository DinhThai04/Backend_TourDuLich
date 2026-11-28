package com.sgutour.catalog.search.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.tour.service.TourDeparturesChangedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogSyncTest {
    @Test void catalogAndDepartureEventsInvalidateOnlyAfterCommit() {
        var service = mock(TourSearchService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(org.springframework.transaction.annotation.ProxyTransactionManagementConfiguration.class);
            context.registerBean(CatalogSearchListener.class, () -> new CatalogSearchListener(service));
            context.refresh();
            var tx = new TransactionTemplate(new AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
                @Override protected void doCommit(DefaultTransactionStatus status) {}
                @Override protected void doRollback(DefaultTransactionStatus status) {}
            });
            tx.executeWithoutResult(status -> {
                context.publishEvent(new CatalogChangedEvent("rolled-back"));
                status.setRollbackOnly();
            });
            verifyNoInteractions(service);
            tx.executeWithoutResult(status -> {
                context.publishEvent(new CatalogChangedEvent("tour-updated"));
                context.publishEvent(new TourDeparturesChangedEvent());
                verifyNoInteractions(service);
            });
            verify(service, times(2)).invalidateCache();
        }
    }

    @Test void sqlFailureReportsUnavailableWithoutClaimingSync() {
        var backend = mock(TourSearchBackend.class);
        @SuppressWarnings("unchecked") var redis = (RedisTemplate<String, Object>) mock(RedisTemplate.class);
        when(backend.countAll()).thenThrow(new DataAccessResourceFailureException("fixture"));
        var service = new TourSearchService(backend, redis);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class, service::sync).getStatusCode());
        verifyNoInteractions(redis);
    }

    @Test void failedCacheInvalidationIsRetriedBeforeTheNextRead() {
        var backend = mock(TourSearchBackend.class);
        @SuppressWarnings("unchecked") var redis = (RedisTemplate<String, Object>) mock(RedisTemplate.class);
        @SuppressWarnings("unchecked") var values = (ValueOperations<String, Object>) mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment("sgu-tour:search:v2:generation"))
                .thenThrow(new DataAccessResourceFailureException("fixture")).thenReturn(1L);
        when(backend.findAll(any())).thenAnswer(call -> org.springframework.data.domain.Page.empty(call.getArgument(0)));
        var service = new TourSearchService(backend, redis);
        service.invalidateCache();
        assertTrue(service.findAll(0, 10).isEmpty());
        verify(values, times(2)).increment("sgu-tour:search:v2:generation");
    }
}
