package com.example.booking_service.reservation;

import com.example.booking_service.dto.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/operations/departures")
public class DepartureManifestController {
    public record Mark(@NotNull DepartureManifestService.Attendance status, @Size(max = 500) String note) {}
    public record Confirmation(java.time.LocalDateTime actualDepartureAt, @Size(max = 500) String reason) {}
    public record Complete(@NotBlank @Size(max = 500) String note, boolean override) {}

    public record Assignment(@Positive Integer accountId, boolean forceOverride, @Size(max = 500) String reason) {}
    public record DeclineRequest(@NotBlank @Size(max = 500) String reason) {}
    public record IncidentCreateRequest(@NotNull DepartureIncidentService.Severity severity,
                                        @NotNull DepartureIncidentService.Category category,
                                        @NotBlank @Size(max = 200) String title,
                                        @NotBlank @Size(max = 2000) String description) {}
    public record IncidentUpdateRequest(@NotNull DepartureIncidentService.Status status,
                                        @Size(max = 1000) String resolutionNote) {}
    public record QrResolveRequest(@NotBlank String token) {}
    public record BatchAttendanceRequest(@Positive int bookingId, @NotNull List<Integer> customerIds,
                                         @NotNull DepartureManifestService.Attendance status,
                                         String method, @Size(max = 500) String note) {}
    public record ReportRequest(boolean submit, @NotBlank @Size(max = 2000) String summary,
                                @Size(max = 1000) String incidentNote, @Size(max = 1000) String handoverNote) {}
    public record ReviewRequest(@NotNull Boolean approve, @Size(max = 500) String comment) {}
    public record ProgressRequest(@NotNull DepartureManifestService.Progress status, @Size(max = 500) String note) {}

    private final DepartureManifestService service;
    private final DepartureReadiness readiness;
    private final DepartureIncidentService incidents;
    private final TicketQrService qrService;

    @org.springframework.beans.factory.annotation.Autowired
    public DepartureManifestController(DepartureManifestService service, DepartureReadiness readiness,
                                       @org.springframework.beans.factory.annotation.Autowired(required = false) DepartureIncidentService incidents,
                                       @org.springframework.beans.factory.annotation.Autowired(required = false) TicketQrService qrService) {
        this.service = service;
        this.readiness = readiness;
        this.incidents = incidents;
        this.qrService = qrService;
    }

    public DepartureManifestController(DepartureManifestService service, DepartureReadiness readiness) {
        this(service, readiness, null, null);
    }

    @GetMapping("/alerts")
    public ApiResponse<DepartureReadiness.Page> alerts(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Integer bookingId,
            @RequestParam(required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate day) {
        return ApiResponse.<DepartureReadiness.Page>builder().result(readiness.alerts(page, size, bookingId, day)).build();
    }

    @GetMapping("/{departureId}/manifest")
    public ApiResponse<DepartureManifestService.Manifest> get(@PathVariable int departureId) {
        return response(service.get(departureId));
    }

    @PutMapping("/{departureId}/manifest/passengers/{customerId}")
    public ApiResponse<DepartureManifestService.Manifest> mark(@PathVariable int departureId,
            @PathVariable int customerId, @Valid @RequestBody Mark request) {
        return response(service.mark(departureId, customerId, request.status(), request.note()));
    }

    @PostMapping("/{departureId}/confirm-departure")
    public ApiResponse<DepartureManifestService.Manifest> confirmDeparture(@PathVariable int departureId,
            @Valid @RequestBody Confirmation request) {
        return response(service.confirmDeparture(departureId, request.actualDepartureAt(), request.reason()));
    }

    @PutMapping("/{departureId}/manifest/completion")
    public ApiResponse<DepartureManifestService.Manifest> complete(@PathVariable int departureId,
            @Valid @RequestBody Complete request) {
        return response(service.complete(departureId, request.note(), request.override()));
    }

    @GetMapping("/assigned")
    public ApiResponse<List<Integer>> assigned() {
        return ApiResponse.<List<Integer>>builder().result(service.assignedDepartures()).build();
    }

    @GetMapping("/assigned/summary")
    public ApiResponse<DepartureManifestService.AssignedSummaryPage> assignedSummary(
            @RequestParam(defaultValue = "all") String scope,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.<DepartureManifestService.AssignedSummaryPage>builder()
                .result(service.assignedSummary(scope, page, size)).build();
    }

    @PutMapping("/{departureId}/manifest/guide")
    public ApiResponse<DepartureManifestService.Manifest> assign(@PathVariable int departureId,
            @Valid @RequestBody Assignment request) {
        return response(service.assign(departureId, request.accountId(), request.forceOverride(), request.reason()));
    }

    @PostMapping("/{departureId}/manifest/guide/acknowledge")
    public ApiResponse<DepartureManifestService.Manifest> acknowledgeGuide(@PathVariable int departureId) {
        return response(service.acknowledgeGuide(departureId));
    }

    @PostMapping("/{departureId}/manifest/guide/decline")
    public ApiResponse<DepartureManifestService.Manifest> declineGuide(@PathVariable int departureId,
            @Valid @RequestBody DeclineRequest request) {
        return response(service.declineGuide(departureId, request.reason()));
    }

    @GetMapping("/{departureId}/manifest/guide-conflicts")
    public ApiResponse<java.util.Map<Integer, Integer>> guideConflicts(@PathVariable int departureId,
            @RequestParam List<Integer> guideIds) {
        return ApiResponse.<java.util.Map<Integer, Integer>>builder().result(service.guideConflicts(departureId, guideIds)).build();
    }

    @GetMapping("/{departureId}/manifest/contacts")
    public ApiResponse<java.util.Map<Integer, String>> contacts(@PathVariable int departureId) {
        return ApiResponse.<java.util.Map<Integer, String>>builder().result(service.contacts(departureId)).build();
    }

    @GetMapping("/{departureId}/manifest/report")
    public ApiResponse<DepartureManifestService.Report> report(@PathVariable int departureId) {
        return ApiResponse.<DepartureManifestService.Report>builder().result(service.report(departureId)).build();
    }

    @PutMapping("/{departureId}/manifest/report")
    public ApiResponse<DepartureManifestService.Report> saveReport(@PathVariable int departureId,
            @Valid @RequestBody ReportRequest request) {
        return ApiResponse.<DepartureManifestService.Report>builder().result(service.saveReport(departureId,
                request.submit(), request.summary().strip(), request.incidentNote(), request.handoverNote())).build();
    }

    @PostMapping("/{departureId}/manifest/report/review")
    public ApiResponse<DepartureManifestService.Report> review(@PathVariable int departureId,
            @Valid @RequestBody ReviewRequest request) {
        return ApiResponse.<DepartureManifestService.Report>builder()
                .result(service.review(departureId, request.approve(), request.comment())).build();
    }

    @GetMapping("/{departureId}/manifest/itinerary")
    public ApiResponse<List<DepartureManifestService.Checkpoint>> checkpoints(@PathVariable int departureId) {
        return ApiResponse.<List<DepartureManifestService.Checkpoint>>builder().result(service.checkpoints(departureId)).build();
    }

    @PatchMapping("/{departureId}/manifest/itinerary/{itineraryId}")
    public ApiResponse<List<DepartureManifestService.Checkpoint>> progress(@PathVariable int departureId,
            @PathVariable int itineraryId, @Valid @RequestBody ProgressRequest request) {
        return ApiResponse.<List<DepartureManifestService.Checkpoint>>builder()
                .result(service.progress(departureId, itineraryId, request.status(), request.note())).build();
    }

    @GetMapping("/{departureId}/manifest/incidents")
    public ApiResponse<List<DepartureIncidentService.Incident>> listIncidents(@PathVariable int departureId) {
        return ApiResponse.<List<DepartureIncidentService.Incident>>builder()
                .result(incidents.list(departureId)).build();
    }

    @PostMapping("/{departureId}/manifest/incidents")
    public ApiResponse<DepartureIncidentService.Incident> createIncident(@PathVariable int departureId,
            @Valid @RequestBody IncidentCreateRequest request) {
        return ApiResponse.<DepartureIncidentService.Incident>builder()
                .result(incidents.create(departureId, request.severity(), request.category(),
                        request.title(), request.description())).build();
    }

    @PatchMapping("/{departureId}/manifest/incidents/{incidentId}")
    public ApiResponse<DepartureIncidentService.Incident> updateIncident(@PathVariable int departureId,
            @PathVariable long incidentId, @Valid @RequestBody IncidentUpdateRequest request) {
        return ApiResponse.<DepartureIncidentService.Incident>builder()
                .result(incidents.update(departureId, incidentId, request.status(), request.resolutionNote())).build();
    }

    @PostMapping("/{departureId}/manifest/qr-resolve")
    public ApiResponse<TicketQrService.QrResolveResponse> resolveQr(@PathVariable int departureId,
            @Valid @RequestBody QrResolveRequest request) {
        return ApiResponse.<TicketQrService.QrResolveResponse>builder()
                .result(qrService.resolve(departureId, request.token())).build();
    }

    @PutMapping("/{departureId}/manifest/passengers/batch")
    public ApiResponse<DepartureManifestService.Manifest> markBatch(@PathVariable int departureId,
            @Valid @RequestBody BatchAttendanceRequest request) {
        return response(service.markBatch(departureId, request.bookingId(), request.customerIds(),
                request.status(), request.method(), request.note()));
    }

    @GetMapping(value = "/{departureId}/manifest/export", produces = "text/csv; charset=UTF-8")
    public org.springframework.http.ResponseEntity<String> exportCsv(@PathVariable int departureId,
            @RequestParam(defaultValue = "csv") String format) {
        if (!"csv".equalsIgnoreCase(format)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Chỉ hỗ trợ định dạng CSV.");
        }
        String csv = service.exportCsv(departureId);
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"manifest-departure-" + departureId + ".csv\"")
                .body(csv);
    }

    private ApiResponse<DepartureManifestService.Manifest> response(DepartureManifestService.Manifest manifest) {
        return ApiResponse.<DepartureManifestService.Manifest>builder().result(manifest).build();
    }
}
