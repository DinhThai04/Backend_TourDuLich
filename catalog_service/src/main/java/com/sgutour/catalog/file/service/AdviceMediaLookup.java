package com.sgutour.catalog.file.service;

import com.sgutour.catalog.file.dto.response.TourFileResponse;

import java.util.List;

public interface AdviceMediaLookup {
    List<TourFileResponse> media(List<String> tourIds);
}
