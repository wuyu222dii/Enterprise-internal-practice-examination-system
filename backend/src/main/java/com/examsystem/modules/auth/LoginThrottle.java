package com.examsystem.modules.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** Only failed requests pass through this shared, rolling source limiter. */
@Service
@Profile("!test")
public class LoginThrottle {
    // The source goes below 100 when its 100th newest failure leaves the 60-second window.
    // Keep its last delay for one more minute, then remove all state.
    private static final DefaultRedisScript<Long> RECORD = new DefaultRedisScript<>("""
            local clock = redis.call('TIME')
            local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - 60000)
            redis.call('ZADD', KEYS[1], now, ARGV[1])
            redis.call('ZREMRANGEBYRANK', KEYS[1], 0, -151)
            redis.call('EXPIRE', KEYS[1], 60)
            local count = redis.call('ZCARD', KEYS[1])
            if count < 100 then return tonumber(redis.call('GET', KEYS[2]) or '0') end
            local boundary = redis.call('ZREVRANGE', KEYS[1], 99, 99, 'WITHSCORES')
            local delay = math.min(5000, 100 * (count - 99))
            redis.call('SET', KEYS[2], delay, 'PX', tonumber(boundary[2]) + 120000 - now)
            return delay
            """, Long.class);

    private final StringRedisTemplate redis;

    public LoginThrottle(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public long recordFailure(String address) {
        String prefix = "login:{" + address + "}:";
        Long delay = redis.execute(RECORD, List.of(prefix + "attempts", prefix + "delay"), UUID.randomUUID().toString());
        return delay == null ? 0 : delay;
    }
}
