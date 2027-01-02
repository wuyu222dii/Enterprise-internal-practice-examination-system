package com.examsystem.modules.learning.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record LearningSummary(
        String month, String currentMonth, int minPeople, boolean hasRoster, List<Row> practice, List<Row> mock
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Row(
            String label, boolean suppressed, Double participation, Double accuracy, List<WeakTopic> weakTopics
    ) {
    }

    public record WeakTopic(String bankName, String name, double accuracy) {
    }
}
