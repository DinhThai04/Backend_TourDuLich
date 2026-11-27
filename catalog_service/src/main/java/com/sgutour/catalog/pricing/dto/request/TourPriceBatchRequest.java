package com.sgutour.catalog.pricing.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class TourPriceBatchRequest {
    @NotNull(message = "Thiếu danh sách mã bảng giá")
    @Size(min = 1, max = 100, message = "Cần từ 1 đến 100 mã bảng giá")
    private List<@NotNull @Positive Long> ids;
}
