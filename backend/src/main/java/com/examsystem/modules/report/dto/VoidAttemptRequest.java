package com.examsystem.modules.report.dto;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Map;

public record VoidAttemptRequest(String employeeVisibleReason, String internalReason) {
    // Keep non-text values invalid even when the JSON mapper permits scalar-to-string coercion.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static VoidAttemptRequest from(Map<String, Object> body) {
        return new VoidAttemptRequest(
                body.get("employeeVisibleReason") instanceof String visible ? visible : null,
                body.get("internalReason") instanceof String internal ? internal : null);
    }
}
