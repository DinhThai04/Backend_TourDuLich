package com.sgutour.catalog.tour.service;

import com.sgutour.catalog.common.dto.ApiResponse;
import com.sgutour.catalog.pricing.dto.response.TourPriceResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriceBatchLoaderTest {

    @Test
    void chunksDistinctIdsIntoBatchesOfHundredAndDirectHelperFetchesInBatches() {
        List<Long> ids = new ArrayList<>();
        LongStream.rangeClosed(1, 205).forEach(ids::add);
        ids.add(1L);

        List<Integer> batchSizes = new ArrayList<>();
        List<TourPriceResponse> loaded = PriceBatchLoader.load(ids, req -> {
            batchSizes.add(req.getIds().size());
            return ApiResponse.<List<TourPriceResponse>>builder()
                    .code(1000)
                    .result(req.getIds().stream()
                            .map(id -> TourPriceResponse.builder().id(id).adultPrice(BigDecimal.TEN).build())
                            .toList())
                    .build();
        });

        assertEquals(List.of(100, 100, 5), batchSizes);
        assertEquals(205, loaded.size());

        List<Integer> directBatchSizes = new ArrayList<>();
        List<TourPriceResponse> direct = PriceBatchLoader.loadDirect(ids, batch -> {
            directBatchSizes.add(batch.size());
            return batch.stream()
                    .map(id -> TourPriceResponse.builder().id(id).adultPrice(BigDecimal.TEN).build())
                    .toList();
        });
        assertEquals(List.of(100, 100, 5), directBatchSizes);
        assertEquals(205, direct.size());
    }

    @Test
    void degradedHelpersReturnEmptyOrNullOnFailure() {
        assertTrue(PriceBatchLoader.loadAvailableDirect(List.of(1L), ids -> {
            throw new IllegalStateException("down");
        }).isEmpty());
        assertNull(PriceBatchLoader.oneOrNullDirect(1L, id -> {
            throw new IllegalStateException("down");
        }));
    }
}
