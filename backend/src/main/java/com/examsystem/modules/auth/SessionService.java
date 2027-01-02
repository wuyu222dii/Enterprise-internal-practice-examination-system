package com.examsystem.modules.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;

@Service
@Profile("!test")
public class SessionService {

    private static final String SESSION_KEY_PREFIX = "session:";
    private static final String EMPLOYEE_SESSIONS_PREFIX = "employee:sessions:";
    private static final Set<String> CLIENTS = Set.of("miniProgram", "examWeb", "adminWeb");

    private final RedisTemplate<String, String> redisTemplate;
    private final Duration sessionTtl;

    public SessionService(
            RedisTemplate<String, String> redisTemplate,
            @Value("${exam.security.session-ttl-hours:24}") int sessionTtlHours
    ) {
        this.redisTemplate = redisTemplate;
        this.sessionTtl = Duration.ofHours(sessionTtlHours);
    }

    public record Session(String employeeId, String clientType, String wechatFingerprint) {
        static Session fromLogin(String employeeId, String clientType, String openId) {
            return new Session(employeeId, clientType, fingerprint(openId));
        }

        public boolean matchesWechat(String openId) {
            return "miniProgram".equals(clientType) && !wechatFingerprint.isEmpty()
                    && wechatFingerprint.equals(fingerprint(openId));
        }

        private static String fingerprint(String openId) {
            if (openId == null || openId.isBlank()) {
                return "";
            }
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(openId.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public void storeSession(String token, Session session) {
        String employeeId = session.employeeId();
        String value = String.join(":", employeeId, session.clientType(), session.wechatFingerprint());
        redisTemplate.opsForValue().set(sessionKey(token), value, sessionTtl);
        redisTemplate.opsForSet().add(employeeSessionsKey(employeeId), token);
        redisTemplate.expire(employeeSessionsKey(employeeId), sessionTtl);
    }

    public Optional<Session> getSession(String token) {
        String value = redisTemplate.opsForValue().get(sessionKey(token));
        if (value == null) {
            return Optional.empty();
        }
        String[] fields = value.split(":", -1);
        // Legacy employee-only sessions must reauthenticate to acquire a client scope.
        if (fields.length != 3 || fields[0].isBlank() || !CLIENTS.contains(fields[1])) {
            return Optional.empty();
        }
        if ("miniProgram".equals(fields[1]) && fields[2].length() != 64) {
            return Optional.empty();
        }
        return Optional.of(new Session(fields[0], fields[1], fields[2]));
    }

    public void invalidateSession(String token) {
        Optional<String> employeeId = getSession(token).map(Session::employeeId);
        redisTemplate.delete(sessionKey(token));
        employeeId.ifPresent(id -> redisTemplate.opsForSet().remove(employeeSessionsKey(id), token));
    }

    protected Set<String> tokensFor(String employeeId) {
        Set<String> tokens = redisTemplate.opsForSet().members(employeeSessionsKey(employeeId));
        return tokens == null ? Set.of() : tokens;
    }

    public void invalidateAdminSessions(String employeeId) {
        for (String token : tokensFor(employeeId)) {
            if (getSession(token).filter(s -> "adminWeb".equals(s.clientType())).isPresent()) {
                invalidateSession(token);
            }
        }
    }

    public void invalidateOtherSessions(String employeeId, String currentToken) {
        for (String token : tokensFor(employeeId)) {
            if (!token.equals(currentToken)) {
                invalidateSession(token);
            }
        }
    }

    public void invalidateAllSessions(String employeeId) {
        for (String token : tokensFor(employeeId)) {
            redisTemplate.delete(sessionKey(token));
        }
        redisTemplate.delete(employeeSessionsKey(employeeId));
    }

    private String sessionKey(String token) {
        return SESSION_KEY_PREFIX + token;
    }

    private String employeeSessionsKey(String employeeId) {
        return EMPLOYEE_SESSIONS_PREFIX + employeeId;
    }
}
