package com.examsystem.modules.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record SmsSendRequest(
        @NotBlank @Pattern(regexp = "[0-9]{11}") String phone,
        @NotBlank @Pattern(regexp = "resetPassword|bindMiniProgram|unbindMiniProgram") String purpose
) {
}
