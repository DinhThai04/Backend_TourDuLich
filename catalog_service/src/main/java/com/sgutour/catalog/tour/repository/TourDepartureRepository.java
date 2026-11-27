package com.sgutour.catalog.tour.repository;

import com.sgutour.catalog.tour.dto.response.UpcomingDepartureResponse;
import com.sgutour.catalog.tour.entity.TourDeparture;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TourDepartureRepository extends JpaRepository<TourDeparture, Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from TourDeparture d where d.id=:id")
    Optional<TourDeparture> lockById(@Param("id") int id);

    int countByTourId(int tourId);
    List<TourDeparture> findByTourId(int tourId);
    List<TourDeparture> findByTourId(int tourId, Pageable pageable);
    boolean existsByTourIdAndDepartureDate(int tourId, LocalDateTime departureDate);

    @Query("""
            select new com.sgutour.catalog.tour.dto.response.UpcomingDepartureResponse(
                d.id, t.id, t.tourTitle, d.tourCode, d.departureDate, d.availableSeats, d.capacity)
            from TourDeparture d join d.tour t
            where d.departureDate >= :from and d.departureDate < :until
              and d.operationalStatus = 'OPEN'
            order by d.departureDate, d.id
            """)
    Slice<UpcomingDepartureResponse> findUpcoming(@Param("from") LocalDateTime from,
                                                  @Param("until") LocalDateTime until, Pageable page);

    @Query("""
            select d from TourDeparture d
            join fetch d.tour
            where d.tour.id in :tourIds
              and d.departureDate > :now
              and d.operationalStatus = 'OPEN'
            order by d.departureDate, d.id
            """)
    List<TourDeparture> findOpenFutureByTourIds(@Param("tourIds") List<Integer> tourIds,
                                                @Param("now") LocalDateTime now);
}
