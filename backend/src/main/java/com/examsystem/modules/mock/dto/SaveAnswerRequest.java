package com.examsystem.modules.mock.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record SaveAnswerRequest(
        @NotNull List<@NotNull String> answer,
        @NotNull @Min(1) Integer answerVersion
) {
}
