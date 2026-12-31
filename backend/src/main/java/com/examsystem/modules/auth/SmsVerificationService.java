package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;

import java.time.Instant;

public interface SmsVerificationService {

    void sendCode(String phone, String purpose, String employeeId);

    VerificationResult verifyCode(String phone, String code, String purpose, String employeeId);

    void consumeVerificationToken(String token, String phone, String purpose, String employeeId);

    record VerificationResult(String verificationToken, Instant expiresAt) {}

    static BusinessException invalidCode() {
        return BusinessException.of(ErrorCode.AUTH_INVALID_CREDENTIALS, "验证信息无效或已过期", 401);
    }

    static BusinessException rateLimited() {
        return BusinessException.of(ErrorCode.AUTH_SMS_RATE_LIMITED, "发送次数已达限制，请稍后重试", 429);
    }
}
