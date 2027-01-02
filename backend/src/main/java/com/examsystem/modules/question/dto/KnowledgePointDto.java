package com.examsystem.modules.question.dto;

import com.examsystem.modules.question.entity.KnowledgePoint;

public record KnowledgePointDto(String id, String categoryId, String name) {
    public static KnowledgePointDto from(KnowledgePoint point) {
        return new KnowledgePointDto(point.getId(), point.getCategoryId(), point.getName());
    }
}
