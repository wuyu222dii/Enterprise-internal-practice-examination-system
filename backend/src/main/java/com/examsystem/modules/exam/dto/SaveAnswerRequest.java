package com.examsystem.modules.exam.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record SaveAnswerRequest(
        @NotNull List<@NotNull String> answer,
        @NotNull @Min(1) Integer answerVersion
) {
    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("仅接受答案和版本");
    }
}
