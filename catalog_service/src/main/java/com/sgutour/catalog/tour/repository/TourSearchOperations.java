package com.sgutour.catalog.tour.repository;

import com.sgutour.catalog.tour.entity.Tour;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.time.LocalDateTime;

public interface TourSearchOperations {
    Page<Tour> findByEarliestDeparture(Specification<Tour> filters, Pageable page, LocalDateTime now, LocalDate day);
}
