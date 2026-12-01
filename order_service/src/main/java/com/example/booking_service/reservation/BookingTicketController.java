package com.example.booking_service.reservation;

import com.example.booking_service.dto.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/bookings")
public class BookingTicketController {
    private final TicketQrService qrService;

    public BookingTicketController(TicketQrService qrService) {
        this.qrService = qrService;
    }

    @GetMapping("/{id}/ticket-token")
    public ApiResponse<TicketQrService.TicketTokenResponse> ticketToken(@PathVariable int id) {
        return ApiResponse.<TicketQrService.TicketTokenResponse>builder()
                .result(qrService.issueToken(id)).build();
    }
}
