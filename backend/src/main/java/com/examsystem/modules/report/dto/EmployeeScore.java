package com.examsystem.modules.report.dto;

import java.math.BigDecimal;

public record EmployeeScore(
        String employeeId, String employeeNo, String displayName, String departmentPath,
        String participationStatus, int totalAttempts, int validAttempts, BigDecimal totalScore,
        BigDecimal maxScore, Boolean passed, Long effectiveSeconds, String officialAttemptId,
        Integer officialAttemptNumber
) {
}
