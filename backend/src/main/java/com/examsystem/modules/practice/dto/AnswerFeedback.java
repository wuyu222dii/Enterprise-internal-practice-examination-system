package com.examsystem.modules.practice.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record AnswerFeedback(
        @JsonProperty("isCorrect") boolean correct, List<String> standardAnswer,
        String explanation, String wrongBookStatus
) {
}
