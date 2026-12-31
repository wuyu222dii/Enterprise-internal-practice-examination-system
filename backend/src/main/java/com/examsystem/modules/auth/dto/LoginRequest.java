package com.examsystem.modules.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank String employeeNo,
        @NotBlank String password,
        @NotBlank @Pattern(regexp = "miniProgram|examWeb|adminWeb") String clientType,
        @Size(max = 512) String code
) {
}
