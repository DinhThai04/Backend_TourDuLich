package com.sgutour.catalog.tour;

import com.sgutour.catalog.common.exception.CatalogExceptionHandler;
import com.sgutour.catalog.tour.controller.TourDepartureController;
import com.sgutour.catalog.tour.service.TourDepartureService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RequestErrorHandlingTest {

    @Test
    void malformedJsonAndInvalidPathIdsReturnStructured400() throws Exception {
        TourDepartureService service = mock(TourDepartureService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TourDepartureController(service))
                .setControllerAdvice(new CatalogExceptionHandler())
                .build();

        mvc.perform(post("/tour-departures")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"capacity\":\"not-a-number\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1400));

        mvc.perform(get("/tour-departures/not-an-int"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1400));

        verifyNoInteractions(service);
    }
}
