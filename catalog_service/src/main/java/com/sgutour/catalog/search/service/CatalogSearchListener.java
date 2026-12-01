package com.sgutour.catalog.search.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.tour.service.TourDeparturesChangedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class CatalogSearchListener {
    private final TourSearchService tourSearchService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCatalogChanged(CatalogChangedEvent event) {
        tourSearchService.invalidateCache();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onDeparturesChanged(TourDeparturesChangedEvent event) {
        tourSearchService.invalidateCache();
    }
}
