package com.sgutour.catalog.pricing;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.pricing.dto.request.TourPriceRequest;
import com.sgutour.catalog.pricing.entity.TourPrice;
import com.sgutour.catalog.pricing.repository.TourPriceRepository;
import com.sgutour.catalog.pricing.service.TourPriceService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TourPriceServiceTxTest {

    @Test
    void updatePriceResolvesAdminActorStrictlyBeforeOpeningTransactionAndEmitsOutboxAndEvent() {
        TourPriceRepository repository = mock(TourPriceRepository.class);
        OperationAudit audit = mock(OperationAudit.class);
        CatalogAdminAuditEvents adminAudit = mock(CatalogAdminAuditEvents.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        var actor = new CatalogAdminAuditEvents.Actor(99L, "admin", "SUPER_ADMIN", true);
        when(adminAudit.currentActor()).thenReturn(actor);

        TourPrice existing = TourPrice.builder()
                .id(7L)
                .adultPrice(new BigDecimal("1000000"))
                .childPrice(BigDecimal.ZERO)
                .toddlerPrice(BigDecimal.ZERO)
                .infantPrice(BigDecimal.ZERO)
                .singleSupplementPrice(BigDecimal.ZERO)
                .build();
        when(repository.lockById(7L)).thenReturn(Optional.of(existing));
        when(repository.save(any(TourPrice.class))).thenAnswer(inv -> inv.getArgument(0));

        var service = new TourPriceService(repository, audit, adminAudit, txManager, publisher);
        var req = TourPriceRequest.builder()
                .adultPrice(new BigDecimal("1500000"))
                .childPrice(new BigDecimal("700000"))
                .toddlerPrice(BigDecimal.ZERO)
                .infantPrice(BigDecimal.ZERO)
                .singleSupplementPrice(BigDecimal.ZERO)
                .build();

        var updated = service.updatePrice(7L, req);
        assertEquals(0, new BigDecimal("1500000").compareTo(updated.getAdultPrice()));

        InOrder order = inOrder(adminAudit, txManager, repository);
        order.verify(adminAudit).currentActor();
        order.verify(txManager).getTransaction(any(TransactionDefinition.class));
        order.verify(repository).lockById(7L);
        order.verify(repository).save(any(TourPrice.class));
        order.verify(adminAudit).record(eq("pricing_outbox"), eq(actor), eq("PRICE_UPDATED"), eq("FINANCE"),
                eq("PRICE"), eq(7L), any(), any(), any(), any(), any());

        verify(publisher).publishEvent(argThat((Object evt) -> evt instanceof CatalogChangedEvent e
                && "price.updated:7".equals(e.reason())));
    }
}
