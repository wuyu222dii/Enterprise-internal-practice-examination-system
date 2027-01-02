package com.examsystem.modules.outage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

public sealed interface OutageDetection {

    record NoImpact(String status) implements OutageDetection {
    }

    record Event(
            String id, String status, List<String> affectedExamIds, int latestProposalVersion,
            String source, Instant candidateStartedAt, Instant openIntervalEnd, List<String> lockedExamIds,
            String phase, Instant createdAt, @JsonInclude(JsonInclude.Include.NON_NULL) List<Proposal> proposals
    ) implements OutageDetection {
    }

    record Proposal(String id, int version, String status, Object proposal, boolean editable, Instant decidedAt) {
    }
}
