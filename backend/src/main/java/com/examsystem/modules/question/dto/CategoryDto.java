package com.examsystem.modules.question.dto;

import com.examsystem.modules.question.entity.Category;

public record CategoryDto(String id, String questionBankId, String name) {
    public static CategoryDto from(Category category) {
        return new CategoryDto(category.getId(), category.getQuestionBankId(), category.getName());
    }
}
