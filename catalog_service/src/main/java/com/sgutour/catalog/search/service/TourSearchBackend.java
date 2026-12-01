package com.sgutour.catalog.search.service;

import com.sgutour.catalog.search.dto.TourDocument;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

public interface TourSearchBackend {
    Page<TourDocument> findAll(PageRequest pageable);

    Page<TourDocument> search(String destinationLocation, String priceRange, String departureDate, String keyword, PageRequest pageable);

    int countAll();
}
