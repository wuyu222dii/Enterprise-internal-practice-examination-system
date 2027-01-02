package com.examsystem.modules.exam.dto;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Map;

public record CancelExamRequest(String employeeVisibleReason, String internalReason) {

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static CancelExamRequest from(Map<String, String> fields) {
        return new CancelExamRequest(fields.get("employeeVisibleReason"), fields.get("internalReason"));
    }
}
