package com.examsystem.modules.question.dto;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.question.entity.QuestionVersion;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record QuestionVersionDto(
        String id,
        String questionId,
        int versionNo,
        String categoryId,
        String categoryName,
        String knowledgePointId,
        String knowledgePointName,
        String type,
        String stem,
        List<Map<String, Object>> options,
        List<String> standardAnswer,
        String explanation,
        String difficulty,
        BigDecimal defaultScore,
        String status,
        Instant createdAt
) {
    public static QuestionVersionDto from(QuestionVersion version) {
        return new QuestionVersionDto(
                version.getId(), version.getQuestionId(), version.getVersionNo(),
                version.getCategoryIdSnapshot(), version.getCategoryNameSnapshot(),
                version.getKnowledgePointIdSnapshot(), version.getKnowledgePointNameSnapshot(),
                version.getType(), version.getStem(), JsonHelper.toMapList(version.getOptionsJson()),
                JsonHelper.toStringList(version.getStandardAnswer()), version.getExplanation(),
                version.getDifficulty(), version.getDefaultScore(), version.getStatus(), version.getCreatedAt());
    }
}
