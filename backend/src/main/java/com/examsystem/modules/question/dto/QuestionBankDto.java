package com.examsystem.modules.question.dto;

import com.examsystem.modules.question.entity.QuestionBank;

import java.time.Instant;

public record QuestionBankDto(
        String id,
        String name,
        String status,
        boolean practiceEnabled,
        boolean mockEnabled,
        long activeQuestionCount,
        Instant createdAt
) {
    public static QuestionBankDto from(QuestionBank bank, long activeQuestionCount) {
        return new QuestionBankDto(bank.getId(), bank.getName(), bank.getStatus(), bank.isPracticeEnabled(),
                bank.isMockEnabled(), activeQuestionCount, bank.getCreatedAt());
    }
}
