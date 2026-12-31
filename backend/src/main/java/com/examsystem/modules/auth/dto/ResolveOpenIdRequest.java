package com.examsystem.modules.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResolveOpenIdRequest(@NotBlank @Size(max = 512) String code) {
}
