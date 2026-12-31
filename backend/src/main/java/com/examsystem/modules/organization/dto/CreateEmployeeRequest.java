package com.examsystem.modules.organization.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateEmployeeRequest(
        @NotBlank @Size(max = 50) String employeeNo,
        @NotBlank @Size(max = 100) String displayName,
        @NotBlank String departmentPath,
        @NotBlank @Pattern(regexp = PHONE_PATTERN) String phone
) {
    public static final String PHONE_PATTERN = "[0-9]{11}";

    public CreateEmployeeRequest {
        employeeNo = employeeNo == null ? null : employeeNo.trim();
        displayName = displayName == null ? null : displayName.trim();
        phone = phone == null ? null : phone.trim();
    }
}
