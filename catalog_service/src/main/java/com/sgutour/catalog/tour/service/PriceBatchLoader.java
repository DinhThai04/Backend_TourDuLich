package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.pricing.dto.request.TourPriceBatchRequest;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Internal catalogs can exceed the public pricing endpoint's 100-ID request limit. */
public final class PriceBatchLoader {
    private PriceBatchLoader() {}

    public static List<TourPriceResponse> load(List<Long> ids,
                                               Function<TourPriceBatchRequest, ApiResponse<List<TourPriceResponse>>> fetch) {
        var distinct = ids.stream().distinct().toList();
        List<TourPriceResponse> result = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += 100) {
            var request = new TourPriceBatchRequest();
            request.setIds(distinct.subList(start, Math.min(start + 100, distinct.size())));
            var response = fetch.apply(request);
            if (response == null || response.getCode() != 1000 || response.getResult() == null) {
                throw new IllegalStateException("Không tải được bảng giá");
            }
            result.addAll(response.getResult());
        }
        return result;
    }

    public static List<TourPriceResponse> loadDirect(List<Long> ids,
                                                     Function<List<Long>, List<TourPriceResponse>> fetch) {
        var distinct = ids.stream().distinct().toList();
        List<TourPriceResponse> result = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += 100) {
            var batch = distinct.subList(start, Math.min(start + 100, distinct.size()));
            var response = fetch.apply(batch);
            if (response == null) {
                throw new IllegalStateException("Không tải được bảng giá");
            }
            result.addAll(response);
        }
        return result;
    }

    public static List<TourPriceResponse> loadAvailable(List<Long> ids,
                                                        Function<TourPriceBatchRequest, ApiResponse<List<TourPriceResponse>>> fetch) {
        try {
            return load(ids, fetch);
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    public static List<TourPriceResponse> loadAvailableDirect(List<Long> ids,
                                                              Function<List<Long>, List<TourPriceResponse>> fetch) {
        try {
            return loadDirect(ids, fetch);
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }

    public static TourPriceResponse oneOrNull(Long id, Function<Long, ApiResponse<TourPriceResponse>> fetch) {
        if (id == null) return null;
        try {
            var response = fetch.apply(id);
            return response == null || response.getCode() != 1000 || response.getResult() == null
                    ? null : response.getResult();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    public static TourPriceResponse oneOrNullDirect(Long id, Function<Long, TourPriceResponse> fetch) {
        if (id == null) return null;
        try {
            return fetch.apply(id);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
