package com.examsystem.modules.practice.dto;

public record PracticeBank(
        String id, String name, int availableCount, long wrongBookCount, String sequentialLastQuestionId,
        boolean sequentialRestartAvailable, boolean roundCompleted
) {
}
