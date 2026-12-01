package com.sgutour.catalog.file.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TourFileResponse {
    private String tourId;
    private String url;
}
