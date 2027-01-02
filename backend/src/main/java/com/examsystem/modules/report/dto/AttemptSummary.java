package com.examsystem.modules.report.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record AttemptSummary(
        String attemptId, String employeeId, int attemptNumber, String attemptStatus,
        boolean voided, boolean attentionFlag, String attentionReason, Instant startedAt,
        Instant submittedAt, String employeeVisibleReason, String internalReason,
        BigDecimal totalScore, BigDecimal maxScore, Boolean passed
) {
}
