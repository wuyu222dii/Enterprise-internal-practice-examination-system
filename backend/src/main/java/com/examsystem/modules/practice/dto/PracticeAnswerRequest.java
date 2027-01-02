package com.examsystem.modules.practice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public record PracticeAnswerRequest(@NotBlank String questionVersionId, @NotEmpty List<@NotBlank String> answer) {
}
