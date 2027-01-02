package com.examsystem.modules.question.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateQuestionBankRequest(
        @NotBlank String name,
        Boolean practiceEnabled,
        Boolean mockEnabled
) {
}
