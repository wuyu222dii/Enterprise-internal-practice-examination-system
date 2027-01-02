package com.examsystem.modules.question.dto;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Map;

public record TaxonomyNameRequest(String name) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static TaxonomyNameRequest from(Map<String, String> fields) {
        return new TaxonomyNameRequest(fields.get("name"));
    }
}
