package com.examsystem.modules.auth.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Size;

public record BindMiniProgramRequest(
        @NotBlank String verificationToken,
        @NotBlank @Size(max = 512) String code,
        @JsonAlias({"openId", "openid"}) @Null(message = "请使用微信登录 code 绑定") String miniProgramOpenId
) {
}
