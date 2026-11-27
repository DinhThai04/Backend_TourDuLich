package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.tour.dto.request.VehicleRequest;
import com.sgutour.catalog.tour.dto.response.VehicleResponse;
import com.sgutour.catalog.tour.entity.Vehicle;
import com.sgutour.catalog.tour.repository.VehicleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class VehicleService {
    private static final int MAX_REFERENCE_ROWS = 1000;

    private final VehicleRepository vehicleRepository;

    @Transactional
    public VehicleResponse createVehicle(VehicleRequest vehicleRequest) {
        if (vehicleRepository.existsById(vehicleRequest.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã phương tiện đã tồn tại");
        }
        try {
            vehicleRepository.insertNew(vehicleRequest.getId(), vehicleRequest.getVehicleType(), vehicleRequest.getCapacity());
        } catch (DataIntegrityViolationException taken) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã phương tiện đã tồn tại");
        }
        return VehicleResponse.builder()
                .id(vehicleRequest.getId())
                .name(vehicleRequest.getVehicleType())
                .capacity(vehicleRequest.getCapacity())
                .build();
    }

    public List<VehicleResponse> getAllVehicles() {
        return vehicleRepository.findAll(PageRequest.of(0, MAX_REFERENCE_ROWS))
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    private VehicleResponse toResponse(Vehicle vehicle) {
        return VehicleResponse.builder()
                .id(vehicle.getId())
                .name(vehicle.getVehicleType())
                .capacity(vehicle.getCapacity())
                .build();
    }
}
