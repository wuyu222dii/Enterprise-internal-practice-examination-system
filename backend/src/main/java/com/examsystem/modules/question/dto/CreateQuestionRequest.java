package com.examsystem.modules.question.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateQuestionRequest(
        @NotBlank String categoryId,
        String knowledgePointId,
        @jakarta.validation.Valid @jakarta.validation.constraints.NotNull QuestionVersionInput version
) {
}
