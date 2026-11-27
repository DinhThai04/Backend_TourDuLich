package com.sgutour.catalog.pricing.service;

import com.sgutour.catalog.common.event.CatalogChangedEvent;
import com.sgutour.catalog.common.exception.AppException;
import com.sgutour.catalog.common.exception.ErrorCode;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.pricing.dto.internal.InternalPriceResponse;
import com.sgutour.catalog.pricing.dto.request.TourPriceRequest;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import com.sgutour.catalog.pricing.entity.TourPrice;
import com.sgutour.catalog.pricing.repository.TourPriceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class TourPriceService implements AdvicePricingLookup {

    private static final int MAX_LIST_SIZE = 500;

    private final TourPriceRepository repository;
    private final OperationAudit audit;
    private final CatalogAdminAuditEvents adminAudit;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;

    public TourPriceService(TourPriceRepository repository,
                            OperationAudit audit,
                            CatalogAdminAuditEvents adminAudit,
                            PlatformTransactionManager transactionManager) {
        this(repository, audit, adminAudit, transactionManager, null);
    }

    @Autowired
    public TourPriceService(TourPriceRepository repository,
                            OperationAudit audit,
                            CatalogAdminAuditEvents adminAudit,
                            PlatformTransactionManager transactionManager,
                            ApplicationEventPublisher events) {
        this.repository = repository;
        this.audit = audit;
        this.adminAudit = adminAudit;
        this.transactions = new TransactionTemplate(transactionManager);
        this.events = events;
    }

    public TourPriceResponse createPrice(TourPriceRequest request) {
        VndPricePolicy.validate(request);
        TourPrice tourPrice = TourPrice.builder()
                .adultPrice(request.getAdultPrice())
                .childPrice(request.getChildPrice())
                .toddlerPrice(request.getToddlerPrice())
                .infantPrice(request.getInfantPrice())
                .singleSupplementPrice(request.getSingleSupplementPrice())
                .build();

        TourPriceResponse saved = toResponse(repository.save(tourPrice));
        if (events != null) {
            events.publishEvent(new CatalogChangedEvent("price.created:" + saved.getId()));
        }
        return saved;
    }

    public TourPriceResponse updatePrice(Long id, TourPriceRequest request) {
        VndPricePolicy.validate(request);
        // Resolve actor via auth-service strictly BEFORE opening the DB transaction and row lock.
        var actor = adminAudit == null ? null : adminAudit.currentActor();
        return transactions.execute(status -> {
            TourPrice existing = repository.lockById(id)
                    .orElseThrow(() -> new AppException(ErrorCode.PRICE_NOT_EXISTED));
            var previous = toResponse(existing);

            existing.setAdultPrice(request.getAdultPrice());
            existing.setChildPrice(request.getChildPrice());
            existing.setToddlerPrice(request.getToddlerPrice());
            existing.setInfantPrice(request.getInfantPrice());
            existing.setSingleSupplementPrice(request.getSingleSupplementPrice());

            var updated = toResponse(repository.save(existing));
            if (audit != null) {
                audit.record("PRICE", id, previous.toString(), updated.toString());
            }
            if (adminAudit != null && !previous.toString().equals(updated.toString())) {
                adminAudit.record("pricing_outbox", actor, "PRICE_UPDATED", "FINANCE", "PRICE", id,
                        "Bảng giá #" + id, "Cập nhật bảng giá", null,
                        priceSnapshot(previous), priceSnapshot(updated));
            }
            if (events != null) {
                events.publishEvent(new CatalogChangedEvent("price.updated:" + id));
            }
            return updated;
        });
    }

    public List<TourPriceResponse> getAllPrices() {
        return repository.findAll(PageRequest.of(0, MAX_LIST_SIZE, Sort.by(Sort.Direction.DESC, "id"))).stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public TourPriceResponse getPriceById(Long id) {
        TourPrice tourPrice = repository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.PRICE_NOT_EXISTED));
        return toResponse(tourPrice);
    }

    @Override
    public List<TourPriceResponse> prices(List<Long> ids) {
        return getPricesBatch(ids);
    }

    public List<TourPriceResponse> getPricesBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần từ 1 đến 100 mã bảng giá hợp lệ");
        }
        List<TourPrice> prices = repository.findAllById(ids.stream().distinct().toList());
        return prices.stream().map(this::toResponse).collect(Collectors.toList());
    }

    public List<InternalPriceResponse> getInternalPricesBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần từ 1 đến 100 mã bảng giá hợp lệ");
        }
        return repository.findAllById(ids.stream().distinct().toList()).stream()
                .map(p -> InternalPriceResponse.builder()
                        .id(p.getId())
                        .adultPrice(p.getAdultPrice())
                        .childPrice(p.getChildPrice())
                        .toddlerPrice(p.getToddlerPrice())
                        .infantPrice(p.getInfantPrice())
                        .singleSupplementPrice(p.getSingleSupplementPrice())
                        .build())
                .toList();
    }

    private Map<String, Object> priceSnapshot(TourPriceResponse price) {
        var values = new LinkedHashMap<String, Object>();
        values.put("adultPrice", price.getAdultPrice());
        values.put("childPrice", price.getChildPrice());
        values.put("toddlerPrice", price.getToddlerPrice());
        values.put("infantPrice", price.getInfantPrice());
        values.put("singleSupplementPrice", price.getSingleSupplementPrice());
        return values;
    }

    private TourPriceResponse toResponse(TourPrice tourPrice) {
        return TourPriceResponse.builder()
                .id(tourPrice.getId())
                .adultPrice(tourPrice.getAdultPrice())
                .childPrice(tourPrice.getChildPrice())
                .toddlerPrice(tourPrice.getToddlerPrice())
                .infantPrice(tourPrice.getInfantPrice())
                .singleSupplementPrice(tourPrice.getSingleSupplementPrice())
                .build();
    }
}
