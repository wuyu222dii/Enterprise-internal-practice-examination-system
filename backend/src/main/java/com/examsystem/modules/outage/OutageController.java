package com.examsystem.modules.outage;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.PageDto;
import com.examsystem.modules.outage.dto.OutageDetection;
import com.fasterxml.jackson.annotation.JsonCreator;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/outage-events")
@PreAuthorize("hasAnyRole('ADMIN', 'OUTAGE_DISPOSITION')")
public class OutageController {

    private final OutageService outageService;
    private final MetaFactory metaFactory;

    public OutageController(OutageService outageService, MetaFactory metaFactory) {
        this.outageService = outageService;
        this.metaFactory = metaFactory;
    }

    public record Detection(List<String> affectedExamIds, Instant candidateStartedAt, String reason) {
    }

    public record Confirmation(String confirmationNote) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Confirmation from(Map<String, String> body) {
            return new Confirmation(body.get("confirmationNote"));
        }
    }

    public record Rejection(String rejectReason) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Rejection from(Map<String, String> body) {
            return new Rejection(body.get("rejectReason"));
        }
    }

    @PostMapping({"", "/detect"})
    public ApiResponse<OutageDetection> detect(@RequestBody Detection body) {
        var result = outageService.inject(body.affectedExamIds(), body.candidateStartedAt(), body.reason());
        return ApiResponse.ok(result, metaFactory.build());
    }

    @GetMapping
    public ApiResponse<PageDto<OutageDetection.Event>> listEvents(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(outageService.listEvents(page, pageSize), metaFactory.build());
    }

    @GetMapping("/{id}")
    public ApiResponse<OutageDetection.Event> getEvent(@PathVariable String id) {
        return ApiResponse.ok(outageService.getEvent(id), metaFactory.build());
    }

    @PostMapping("/{id}/proposals/{version}/confirm")
    public ApiResponse<Object> confirmProposal(
            @PathVariable String id,
            @PathVariable int version,
            @RequestBody(required = false) Confirmation body
    ) {
        String note = body != null ? body.confirmationNote() : null;
        outageService.confirmProposal(id, version, note);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/{id}/proposals/{version}/reject")
    public ApiResponse<Object> rejectProposal(
            @PathVariable String id,
            @PathVariable int version,
            @RequestBody Rejection body
    ) {
        outageService.rejectProposal(id, version, body.rejectReason());
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }
}
