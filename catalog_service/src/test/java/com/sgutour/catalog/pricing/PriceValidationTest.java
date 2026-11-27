package com.sgutour.catalog.pricing;

import com.sgutour.catalog.common.exception.CatalogExceptionHandler;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.pricing.config.PriceBatchBodyFilter;
import com.sgutour.catalog.pricing.controller.TourPriceController;
import com.sgutour.catalog.pricing.dto.request.TourPriceRequest;
import com.sgutour.catalog.pricing.entity.TourPrice;
import com.sgutour.catalog.pricing.repository.TourPriceRepository;
import com.sgutour.catalog.pricing.service.TourPriceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PriceValidationTest {
    TourPriceRepository repository;
    TourPriceService service;
    MockMvc mvc;

    @BeforeEach
    void setup() {
        repository = mock(TourPriceRepository.class);
        PlatformTransactionManager noopTx = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
        service = new TourPriceService(
                repository,
                mock(OperationAudit.class),
                mock(CatalogAdminAuditEvents.class),
                noopTx);
        mvc = MockMvcBuilders.standaloneSetup(new TourPriceController(service))
                .setControllerAdvice(new CatalogExceptionHandler())
                .build();
    }

    TourPriceRequest valid() {
        return TourPriceRequest.builder()
                .adultPrice(new BigDecimal("1000000.00"))
                .childPrice(BigDecimal.ZERO)
                .toddlerPrice(BigDecimal.ZERO)
                .infantPrice(BigDecimal.ZERO)
                .singleSupplementPrice(BigDecimal.ZERO)
                .build();
    }

    @Test
    void missingNegativeFractionalAndOversizedAmountsAreRejectedBeforeAnyDatabaseCall() {
        for (BigDecimal amount : Arrays.asList(
                null, new BigDecimal("-1"), BigDecimal.ZERO, new BigDecimal("1000000.01"), new BigDecimal("10000000000"))) {
            var request = valid();
            request.setAdultPrice(amount);
            assertThrows(ResponseStatusException.class, () -> service.createPrice(request));
            assertThrows(ResponseStatusException.class, () -> service.updatePrice(1L, request));
        }
        for (int field = 0; field < 4; field++) {
            for (BigDecimal amount : Arrays.asList(
                    null, new BigDecimal("-1"), new BigDecimal("0.01"), new BigDecimal("10000000000"))) {
                var request = valid();
                switch (field) {
                    case 0 -> request.setChildPrice(amount);
                    case 1 -> request.setToddlerPrice(amount);
                    case 2 -> request.setInfantPrice(amount);
                    default -> request.setSingleSupplementPrice(amount);
                }
                assertThrows(ResponseStatusException.class, () -> service.createPrice(request));
            }
        }
        verifyNoInteractions(repository);
    }

    @Test
    void wholeVndWithDecimalZerosAndFreeChildrenAreAccepted() {
        when(repository.save(any())).thenAnswer(call -> {
            TourPrice p = call.getArgument(0);
            p.setId(1L);
            return p;
        });
        var result = service.createPrice(valid());
        assertEquals(0, result.getAdultPrice().compareTo(new BigDecimal("1000000")));
        assertEquals(BigDecimal.ZERO, result.getChildPrice());
        verify(repository).save(any());
    }

    @Test
    void batchRejectsRawOversizeNullAndNonPositiveIds() {
        for (List<Long> ids : Arrays.asList(
                null, List.<Long>of(), List.of(0L), List.of(-1L), Arrays.asList(1L, null), Collections.nCopies(101, 1L))) {
            assertThrows(ResponseStatusException.class, () -> service.getPricesBatch(ids));
        }
        verifyNoInteractions(repository);
    }

    @Test
    void batchAcceptsMaximumAndDeduplicates() {
        when(repository.findAllById(any())).thenReturn(List.of());
        service.getPricesBatch(Collections.nCopies(100, 1L));
        verify(repository).findAllById(List.of(1L));
    }

    @Test
    void invalidPublicBatchReturns400WithoutQuerying() throws Exception {
        mvc.perform(post("/prices/batch").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[null,0]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(repository);
    }

    @Test
    void invalidPriceReturnsReadable400() throws Exception {
        mvc.perform(post("/prices").contentType(MediaType.APPLICATION_JSON).content("{\"adultPrice\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Giá người lớn")));
        verifyNoInteractions(repository);
    }

    @Test
    void oversizedBodyIsRejectedBeforeJsonParsing() throws Exception {
        var request = new MockHttpServletRequest("POST", "/pricing/prices/batch");
        request.setContent(" ".repeat(8193).getBytes());
        var response = new MockHttpServletResponse();
        new PriceBatchBodyFilter().doFilter(request, response, (req, res) -> fail("Oversized body reached MVC"));
        assertEquals(413, response.getStatus());
        verifyNoInteractions(repository);
    }

    @Test
    void unknownAndMisreportedLengthsStillEnforceActualByteLimit() throws Exception {
        for (int length : new int[]{-1, 1}) {
            var request = new MockHttpServletRequest("POST", "/pricing/prices/batch") {
                @Override
                public long getContentLengthLong() {
                    return length;
                }
            };
            request.setContent(new byte[8193]);
            var response = new MockHttpServletResponse();
            new PriceBatchBodyFilter().doFilter(request, response, (req, res) -> fail("Oversized body reached MVC"));
            assertEquals(413, response.getStatus());
        }
    }

    @Test
    void normalPublicBatchReachesService() throws Exception {
        when(repository.findAllById(List.of(1L))).thenReturn(List.of());
        mvc.perform(post("/prices/batch").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[1]}"))
                .andExpect(status().isOk());
        verify(repository).findAllById(List.of(1L));
    }

    @Test
    void decodedAndMatrixPathsCannotBypassBodyLimit() throws Exception {
        for (String path : List.of("/pricing/prices/%62atch", "/pricing/prices/batch;v=1", "/pricing/prices/batch/")) {
            var request = new MockHttpServletRequest("POST", path);
            request.setContent(new byte[8193]);
            var response = new MockHttpServletResponse();
            new PriceBatchBodyFilter().doFilter(request, response, (req, res) -> fail("Body limit bypassed"));
            assertEquals(413, response.getStatus());
        }
    }
}
