package com.examsystem.modules.importjob.dto;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Map;

public record ConfirmImportRequest(String confirmToken, boolean hierarchyConfirmed) {
    // Both generations of the admin client are supported. The top-level flag takes precedence.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static ConfirmImportRequest from(Map<String, Object> body) {
        Map<?, ?> hierarchy = body.get("hierarchyConfirm") instanceof Map<?, ?> map ? map : Map.of();
        Object pending = body.getOrDefault("confirmPendingHierarchy", hierarchy.get("confirmPendingHierarchy"));
        boolean confirmed = Boolean.TRUE.equals(pending)
                || "true".equalsIgnoreCase(String.valueOf(hierarchy.get("confirmed")));
        return new ConfirmImportRequest(String.valueOf(body.get("confirmToken")), confirmed);
    }
}
