package com.examsystem.modules.practice.dto;

import java.time.Instant;

public record WrongBookItem(
        String id, String questionVersionId, String status, Instant updatedAt, String questionId, int wrongCount,
        Instant reviewDueAt, Instant lastWrongAt, String stem, String type, String categoryName,
        String knowledgePointName, String questionBankId, boolean disabled
) {
}
