package com.sgutour.catalog.tour.repository;

import com.sgutour.catalog.tour.entity.Tour;
import com.sgutour.catalog.tour.entity.TourDeparture;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Transactional(readOnly = true)
public class TourSearchOperationsImpl implements TourSearchOperations {
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Page<Tour> findByEarliestDeparture(Specification<Tour> filters, Pageable page, LocalDateTime now, LocalDate day) {
        var cb = entityManager.getCriteriaBuilder();
        var query = cb.createTupleQuery();
        var root = query.from(Tour.class);
        Predicate predicate = filters.toPredicate(root, query, cb);
        Join<Tour, TourDeparture> departure = root.join("tourDepartures", JoinType.LEFT);
        var future = cb.and(cb.greaterThan(departure.<LocalDateTime>get("departureDate"), now),
                cb.equal(departure.get("operationalStatus"), "OPEN"));
        departure.on(day == null ? future : cb.and(future,
                cb.greaterThanOrEqualTo(departure.get("departureDate"), day.atStartOfDay()),
                cb.lessThan(departure.get("departureDate"), day.plusDays(1).atStartOfDay())));
        Expression<LocalDateTime> first = cb.least(departure.<LocalDateTime>get("departureDate"));
        query.distinct(false);
        query.multiselect(root.get("id"), first).where(predicate).groupBy(root.get("id"))
                .orderBy(cb.asc(cb.<Integer>selectCase().when(cb.isNull(first), 1).otherwise(0)),
                        cb.asc(first), cb.asc(root.get("id")));
        var ids = entityManager.createQuery(query).setFirstResult(Math.toIntExact(page.getOffset()))
                .setMaxResults(page.getPageSize())
                .getResultList().stream().map(row -> row.get(0, Integer.class)).toList();
        var count = cb.createQuery(Long.class);
        var counted = count.from(Tour.class);
        count.select(cb.countDistinct(counted.get("id"))).where(filters.toPredicate(counted, count, cb));
        count.distinct(false);
        long total = entityManager.createQuery(count).getSingleResult();
        if (ids.isEmpty()) return new PageImpl<>(List.of(), page, total);
        var fetched = entityManager.createQuery("""
                        select t from Tour t
                        left join fetch t.departureLocation
                        left join fetch t.destinationLocation
                        left join fetch t.vehicle
                        where t.id in :ids
                        """, Tour.class).setParameter("ids", ids)
                .getResultList().stream().collect(Collectors.toMap(Tour::getId, Function.identity()));
        return new PageImpl<>(ids.stream().map(fetched::get).filter(Objects::nonNull).toList(), page, total);
    }
}
