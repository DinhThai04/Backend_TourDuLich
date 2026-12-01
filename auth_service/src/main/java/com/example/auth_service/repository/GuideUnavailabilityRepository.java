package com.example.auth_service.repository;

import com.example.auth_service.entity.GuideUnavailability;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface GuideUnavailabilityRepository extends JpaRepository<GuideUnavailability, Long> {

    List<GuideUnavailability> findByUserIdOrderByStartAtDesc(Long userId);

    @Query("""
            SELECT COUNT(g) > 0 FROM GuideUnavailability g
            WHERE g.userId = :userId
              AND g.status <> 'CANCELLED'
              AND g.startAt < :endAt
              AND g.endAt > :startAt
            """)
    boolean existsActiveOverlap(@Param("userId") Long userId,
                                @Param("startAt") LocalDateTime startAt,
                                @Param("endAt") LocalDateTime endAt);
}
