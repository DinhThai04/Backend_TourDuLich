package com.sgutour.catalog.tour.operations;

import com.sgutour.catalog.common.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalTime;
import java.util.List;

@RestController
@RequestMapping("/tour-departures/{departureId}/meeting-point")
@RequiredArgsConstructor
public class MeetingPointController {
    public record MeetingPointInput(String address, String landmark, LocalTime arrivalTime, String directionsUrl) {
        DepartureMeetingPoint toMeetingPoint() {
            return new DepartureMeetingPoint(address, landmark, arrivalTime, directionsUrl);
        }
    }

    private final MeetingPointService meetingPoints;

    @GetMapping
    public ApiResponse<DepartureMeetingPoint> get(@PathVariable int departureId,
                                                  @RequestParam(required = false) Integer tourId) {
        return ApiResponse.<DepartureMeetingPoint>builder().result(meetingPoints.get(departureId, tourId)).build();
    }

    @GetMapping("/options")
    public ApiResponse<List<DepartureMeetingPoint>> options(@PathVariable int departureId,
                                                            @RequestParam(required = false) Integer tourId) {
        return ApiResponse.<List<DepartureMeetingPoint>>builder().result(meetingPoints.options(departureId, tourId)).build();
    }

    @PutMapping
    public ApiResponse<DepartureMeetingPoint> put(@PathVariable int departureId, @RequestBody MeetingPointInput input) {
        return ApiResponse.<DepartureMeetingPoint>builder().result(meetingPoints.put(departureId, input.toMeetingPoint())).build();
    }

    @PutMapping("/options")
    public ApiResponse<List<DepartureMeetingPoint>> replace(@PathVariable int departureId,
                                                            @RequestBody List<MeetingPointInput> input) {
        var points = input.stream().map(point -> point == null ? null : point.toMeetingPoint()).toList();
        return ApiResponse.<List<DepartureMeetingPoint>>builder().result(meetingPoints.replace(departureId, points)).build();
    }
}
