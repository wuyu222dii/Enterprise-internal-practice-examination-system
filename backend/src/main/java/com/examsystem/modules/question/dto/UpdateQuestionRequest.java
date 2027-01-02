package com.examsystem.modules.question.dto;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Map;
import java.util.Objects;

public record UpdateQuestionRequest(
        String status,
        String categoryId,
        String knowledgePointId,
        String baseVersionId
) {
    // Missing means unchanged. Explicit null clears the knowledge point.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static UpdateQuestionRequest from(Map<String, String> fields) {
        String point = fields.containsKey("knowledgePointId") ? Objects.toString(fields.get("knowledgePointId"), "") : null;
        return new UpdateQuestionRequest(fields.get("status"), fields.get("categoryId"), point, fields.get("baseVersionId"));
    }
}
