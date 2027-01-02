package com.examsystem.modules.question.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreateQuestionRequest(
        @NotBlank String categoryId,
        String knowledgePointId,
        @Valid @NotNull QuestionVersionInput version
) {
}
