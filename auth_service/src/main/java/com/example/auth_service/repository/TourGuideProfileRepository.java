package com.example.auth_service.repository;

import com.example.auth_service.entity.TourGuideProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface TourGuideProfileRepository extends JpaRepository<TourGuideProfile, Long> {
    boolean existsByGuideCodeIgnoreCase(String guideCode);
    boolean existsByGuideCodeIgnoreCaseAndUserIdNot(String guideCode, Long userId);
    List<TourGuideProfile> findByUserIdIn(Collection<Long> userIds);
}
