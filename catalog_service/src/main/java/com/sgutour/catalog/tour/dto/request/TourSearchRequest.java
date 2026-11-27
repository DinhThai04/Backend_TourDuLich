package com.sgutour.catalog.tour.dto.request;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class TourSearchRequest {
    private String title;
    private String dest;
    private String dep;
    private String veh;
    private String sort;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonDeserialize(using = LocalDateDeserializer.class)
    private LocalDate depD;

    private BigDecimal minP;
    private BigDecimal maxP;
}
