package com.examsystem.modules.organization.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AssistUnbindRequest(
        @NotNull Long wechatRevision,
        @NotBlank @Size(max = 200) String reason
) {
}
