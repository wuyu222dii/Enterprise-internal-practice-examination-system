package com.examsystem.modules.question.dto;

import com.examsystem.modules.question.entity.Question;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

public record QuestionDto(
        String id,
        String questionBankId,
        String categoryId,
        String knowledgePointId,
        String status,
        @JsonInclude(JsonInclude.Include.NON_NULL) String latestVersionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) CurrentVersion currentVersion
) {
    public record CurrentVersion(
            String id,
            int versionNo,
            String type,
            String difficulty,
            String stem,
            BigDecimal defaultScore,
            String status
    ) {
    }

    public static QuestionDto detail(Question question, String versionId) {
        return new QuestionDto(question.getId(), question.getQuestionBankId(), question.getCategoryId(),
                question.getKnowledgePointId(), question.getStatus(), versionId, null);
    }

    public static QuestionDto summary(Question question, QuestionVersion version) {
        if (version == null) {
            return detail(question, null);
        }
        CurrentVersion current = new CurrentVersion(version.getId(), version.getVersionNo(), version.getType(),
                version.getDifficulty(), version.getStem(), version.getDefaultScore(), version.getStatus());
        return new QuestionDto(question.getId(), question.getQuestionBankId(), question.getCategoryId(),
                question.getKnowledgePointId(), question.getStatus(), version.getId(), current);
    }
}
