package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.auth.sms.SmsGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@Profile("!test")
public class RedisSmsVerificationService implements SmsVerificationService {
    private static final Duration TOKEN_TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();
    // Cooldown and daily quota are per phone across all purposes. All keys share one Redis hash slot.
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 1 or tonumber(redis.call('GET', KEYS[2]) or '0') >= 5 then
                return 0
            end
            redis.call('SET', KEYS[1], '1', 'EX', 60)
            redis.call('INCR', KEYS[2])
            redis.call('EXPIREAT', KEYS[2], ARGV[1])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> VERIFY = new DefaultRedisScript<>("""
            local expected = redis.call('HGET', KEYS[1], 'digest')
            if not expected then return 0 end
            if expected == ARGV[1] then
                redis.call('DEL', KEYS[1])
                return 1
            end
            if redis.call('HINCRBY', KEYS[1], 'failures', 1) >= 5 then
                redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);
    private static final DefaultRedisScript<Long> ISSUE = new DefaultRedisScript<>("""
            redis.call('HSET', KEYS[1], 'digest', ARGV[1], 'failures', 0)
            return redis.call('EXPIRE', KEYS[1], 300)
            """, Long.class);

    private final StringRedisTemplate redis;
    private final SmsGateway gateway;
    private final boolean mock;
    private final SecretKeySpec key;

    public RedisSmsVerificationService(StringRedisTemplate redis, SmsGateway gateway, Environment environment,
            @Value("${exam.sms.provider:mock}") String provider,
            @Value("${EXAM_SMS_HMAC_KEY:}") String keyBase64) {
        this.redis = redis;
        this.gateway = gateway;
        this.mock = "mock".equalsIgnoreCase(provider);
        String[] profiles = environment.getActiveProfiles();
        boolean local = profiles.length > 0 && Arrays.stream(profiles).allMatch("local"::equals);
        byte[] secret = Base64.getDecoder().decode(keyBase64.trim());
        if (local && secret.length == 0) {
            secret = new byte[32];
            RANDOM.nextBytes(secret);
        }
        this.key = secret.length == 32 && (local || !mock) ? new SecretKeySpec(secret, "HmacSHA256") : null;
    }

    @Override
    public void sendCode(String phone, String purpose, String employeeId) {
        String prefix = prefix(phone);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"));
        long midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone()).toEpochSecond();
        Long reserved = redis.execute(RESERVE, List.of(prefix + "rate", prefix + "daily:" + now.toLocalDate()),
                Long.toString(midnight));
        if (!Long.valueOf(1L).equals(reserved)) {
            throw SmsVerificationService.rateLimited();
        }
        // Reserve identical limits for unknown numbers without issuing a code or contacting a provider.
        if (employeeId == null) {
            return;
        }
        String code = mock ? "123456" : String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        String subject = subject(phone, purpose, employeeId);
        String codeKey = prefix + "code:" + purpose;
        // Do not accept a code while the provider has not acknowledged the send.
        redis.delete(codeKey);
        try {
            gateway.send(phone, purpose, code);
        } catch (RuntimeException ex) {
            throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "短信服务暂不可用，请稍后再试", 503);
        }
        redis.execute(ISSUE, List.of(codeKey), tag(subject + ":" + code));
    }

    @Override
    public VerificationResult verifyCode(String phone, String code, String purpose, String employeeId) {
        String subject = subject(phone, purpose, employeeId);
        Long valid = redis.execute(VERIFY, List.of(prefix(phone) + "code:" + purpose), tag(subject + ":" + code));
        if (!Long.valueOf(1L).equals(valid)) {
            throw SmsVerificationService.invalidCode();
        }
        String token = "vrf_" + UUID.randomUUID();
        redis.opsForValue().set(tokenKey(token), subject, TOKEN_TTL);
        return new VerificationResult(token, Instant.now().plus(TOKEN_TTL));
    }

    @Override
    public void consumeVerificationToken(String token, String phone, String purpose, String employeeId) {
        String stored = redis.opsForValue().getAndDelete(tokenKey(token));
        if (stored == null || employeeId == null || !stored.equals(subject(phone, purpose, employeeId))) {
            throw SmsVerificationService.invalidCode();
        }
    }

    private String subject(String phone, String purpose, String employeeId) {
        return tag("subject:" + employeeId + ":" + purpose + ":" + phone);
    }

    private String prefix(String phone) {
        return "sms:{" + tag("phone:" + phone) + "}:";
    }

    private String tokenKey(String token) {
        return "sms:token:" + tag("token:" + token);
    }

    private String tag(String input) {
        if (key == null) {
            throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "短信服务未正确配置，请联系管理员", 503);
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("短信校验服务不可用");
        }
    }
}
