package com.examsystem.modules.practice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record PracticeSessionResponse(
        String id, String questionBankId, String mode, String status, int questionCount,
        int currentIndex, Instant createdAt, Instant finishedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Item> items
) {
    public record Item(
            String itemId, int order, String questionVersionId, String type, String stem,
            List<Map<String, Object>> options, String categoryName, String knowledgePointName,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> userAnswer,
            @JsonUnwrapped AnswerFeedback feedback
    ) {
    }
}
