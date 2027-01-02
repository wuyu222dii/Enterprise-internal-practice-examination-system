package com.examsystem.modules.mock.dto;

import com.examsystem.modules.mock.entity.MockAttempt;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record MockAttemptSummary(
        String id, String questionBankId, String status, int questionCount, int durationMinutes,
        Instant startedAt, Instant expiresAt, Instant terminatedAt, String terminateReason
) {
    public static MockAttemptSummary from(MockAttempt attempt) {
        return new MockAttemptSummary(attempt.getId(), attempt.getQuestionBankId(), attempt.getStatus(),
                attempt.getQuestionCount(), attempt.getDurationMinutes(), attempt.getStartedAt(),
                attempt.getExpiresAt(), attempt.getTerminatedAt(), attempt.getTerminateReason());
    }

    public record Detail(
            @JsonUnwrapped MockAttemptSummary summary, Timing timing, List<ConfirmedAnswer> confirmedAnswers
    ) {
    }

    public record Timing(Instant startedAt, Instant expiresAt, long remainingSeconds, Instant serverNow) {
    }

    public record ConfirmedAnswer(String itemId, List<String> answer, int confirmedVersion, String saveStatus) {
    }

    // A replay returns all attempt fields, whereas a fresh creation returns only the status and timing.
    public record Created(
            String attemptId, Map<String, Object> paper,
            @JsonInclude(JsonInclude.Include.NON_NULL) String status,
            @JsonInclude(JsonInclude.Include.NON_NULL) Timing timing,
            @JsonUnwrapped Detail replay
    ) {
    }
}
