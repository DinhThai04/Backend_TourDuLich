package com.sgutour.catalog.tour.repository;

import com.sgutour.catalog.tour.dto.request.TourSearchRequest;
import com.sgutour.catalog.tour.entity.Location;
import com.sgutour.catalog.tour.entity.Tour;
import com.sgutour.catalog.tour.entity.TourDeparture;
import com.sgutour.catalog.tour.entity.Vehicle;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Component
public class TourSpecification {

    private static final char LIKE_ESCAPE = '\\';

    static String likePattern(String value) {
        String escaped = value.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    public static Specification<Tour> build(TourSearchRequest request, LocalDateTime now) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (request.getDest() != null && !request.getDest().isEmpty()) {
                Join<Tour, Location> destinationLocation = root.join("destinationLocation");
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(destinationLocation.get("city")),
                        likePattern(request.getDest()),
                        LIKE_ESCAPE
                ));
            }

            if (request.getDep() != null && !request.getDep().isEmpty()) {
                Join<Tour, Location> departureLocation = root.join("departureLocation");
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(departureLocation.get("city")),
                        likePattern(request.getDep()),
                        LIKE_ESCAPE
                ));
            }

            if (request.getDepD() != null) {
                var dates = query.subquery(Integer.class);
                var departure = dates.from(TourDeparture.class);
                LocalDateTime startOfDay = request.getDepD().atStartOfDay();
                LocalDateTime endOfDay = request.getDepD().plusDays(1).atStartOfDay();
                dates.select(criteriaBuilder.literal(1)).where(
                        criteriaBuilder.equal(departure.get("tour"), root),
                        criteriaBuilder.equal(departure.get("operationalStatus"), "OPEN"),
                        criteriaBuilder.greaterThan(departure.get("departureDate"), now),
                        criteriaBuilder.greaterThanOrEqualTo(departure.get("departureDate"), startOfDay),
                        criteriaBuilder.lessThan(departure.get("departureDate"), endOfDay));
                predicates.add(criteriaBuilder.exists(dates));
            }

            if (request.getVeh() != null && !request.getVeh().isEmpty()) {
                List<String> vehicleIds = Arrays.stream(request.getVeh().split(","))
                        .map(String::trim)
                        .filter(id -> !id.isEmpty())
                        .toList();
                if (!vehicleIds.isEmpty()) {
                    Join<Tour, Vehicle> vehicleJoin = root.join("vehicle");
                    predicates.add(vehicleJoin.get("id").in(vehicleIds));
                }
            }

            if (request.getTitle() != null && !request.getTitle().isEmpty()) {
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(root.get("tourTitle")),
                        likePattern(request.getTitle()),
                        LIKE_ESCAPE
                ));
            }

            if (request.getMinP() != null) {
                predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("basePrice"), request.getMinP()));
            }

            if (request.getMaxP() != null) {
                predicates.add(criteriaBuilder.lessThanOrEqualTo(root.get("basePrice"), request.getMaxP()));
            }

            return criteriaBuilder.and(predicates.toArray(new Predicate[0]));
        };
    }
}
