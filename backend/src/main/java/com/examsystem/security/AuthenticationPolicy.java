package com.examsystem.security;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;

/** Only an explicitly isolated profile may use the demo credentials, mock services or direct loopback. */
@Component
public final class AuthenticationPolicy {
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private final boolean local;
    private final byte[] gatewayKey;

    public AuthenticationPolicy(Environment environment) {
        String[] profiles = environment.getActiveProfiles();
        local = profiles.length > 0 && Arrays.stream(profiles)
                .allMatch(profile -> profile.equals("local") || profile.equals("test"));
        if (!local && (Arrays.asList(profiles).contains("test")
                || "mock".equalsIgnoreCase(environment.getProperty("exam.sms.provider", "mock"))
                || environment.getProperty("exam.wechat.mock-openid", Boolean.class, false))) {
            throw new IllegalStateException("Test accounts and mock identity providers require local/test only");
        }
        String key = environment.getProperty("exam.security.gateway-key", "").trim();
        if (!local || !key.isEmpty()) {
            byte[] decoded = Base64.getDecoder().decode(key);
            if (decoded.length != 32) {
                throw new IllegalStateException("EXAM_GATEWAY_KEY must contain 32 base64-encoded bytes");
            }
            for (String name : Set.of("EXAM_FIELD_KEY", "EXAM_SMS_HMAC_KEY", "EXAM_STORAGE_KEY")) {
                if (MessageDigest.isEqual(decoded, Base64.getDecoder().decode(environment.getProperty(name, "").trim()))) {
                    throw new IllegalStateException("EXAM_GATEWAY_KEY must be independent");
                }
            }
        }
        gatewayKey = key.getBytes(StandardCharsets.UTF_8);
    }

    public boolean demoPassword(String password) {
        return !local && ("Admin@123".equalsIgnoreCase(password) || "Admin@12345".equalsIgnoreCase(password));
    }

    public boolean demoPhone(String employeeId, String phone) {
        // V10 populated both placeholders automatically, including on upgraded databases.
        return !local && (("emp_admin".equals(employeeId) && "13800000001".equals(phone))
                || ("emp_exam".equals(employeeId) && "13800000002".equals(phone)));
    }

    boolean publicEntry(HttpServletRequest request) {
        String entry = request.getHeader("X-Exam-Entry");
        String supplied = request.getHeader("X-Exam-Gateway");
        if (gatewayKey.length == 0) {
            if (!LOOPBACK.contains(request.getRemoteAddr()) || supplied != null) throw untrusted();
            if (entry == null) return false;
        } else if (supplied == null || !MessageDigest.isEqual(gatewayKey, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw untrusted();
        }
        if ("public".equals(entry)) return true;
        if ("internal".equals(entry)) return false;
        throw untrusted();
    }

    private static BusinessException untrusted() {
        return BusinessException.of(ErrorCode.SEC_FORBIDDEN, "请求来源不受信任", 403);
    }
}
