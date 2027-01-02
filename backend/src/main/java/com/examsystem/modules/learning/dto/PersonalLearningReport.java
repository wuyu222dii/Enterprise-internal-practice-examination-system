package com.examsystem.modules.learning.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record PersonalLearningReport(
        int days, Totals practice, Totals mock, List<Daily> daily, List<Score> scores,
        List<Recommendation> recommendations, List<Review> reviews
) {
    public record Totals(int answered, int correct, int unanswered) {
    }

    public record Daily(LocalDate date, Totals practice, Totals mock) {
    }

    public record Score(LocalDate date, String bankName, BigDecimal score, BigDecimal max) {
    }

    public record Review(String questionBankId, String bankName, Instant dueAt, int dueCount) {
    }

    public record Recommendation(
            int answered, int correct, int unanswered, String source, String questionBankId,
            String bankName, String categoryId, String knowledgePointId, String name, int availableCount
    ) {
    }
}
