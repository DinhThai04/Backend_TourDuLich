package com.sgutour.catalog.tour.repository;

import com.sgutour.catalog.tour.entity.Vehicle;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VehicleRepository extends JpaRepository<Vehicle, String> {
    @Modifying
    @Query("insert into Vehicle (id, vehicleType, capacity) values (:id, :vehicleType, :capacity)")
    int insertNew(@Param("id") String id, @Param("vehicleType") String vehicleType, @Param("capacity") Integer capacity);
}
