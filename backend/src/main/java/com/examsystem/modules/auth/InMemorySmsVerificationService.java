package com.examsystem.modules.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
@Profile("test")
public class InMemorySmsVerificationService implements SmsVerificationService {
    private final Map<String, Entry> codes = new HashMap<>();
    private final Map<String, Entry> tokens = new HashMap<>();
    private final Map<String, Quota> quotas = new HashMap<>();

    @Override
    public synchronized void sendCode(String phone, String purpose, String employeeId) {
        Instant now = Instant.now();
        Quota quota = quotas.get(phone);
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        int sent = quota != null && day.equals(quota.day) ? quota.sent : 0;
        if ((quota != null && quota.nextSend.isAfter(now)) || sent >= 5) {
            throw SmsVerificationService.rateLimited();
        }
        quotas.put(phone, new Quota(day, sent + 1, now.plusSeconds(60)));
        if (employeeId != null) {
            codes.put(phone + ":" + purpose, new Entry(phone, purpose, employeeId, now.plusSeconds(300), 0));
        }
    }

    @Override
    public synchronized VerificationResult verifyCode(String phone, String code, String purpose, String employeeId) {
        String key = phone + ":" + purpose;
        Entry entry = codes.remove(key);
        if (entry == null || !entry.expiresAt.isAfter(Instant.now())) {
            throw SmsVerificationService.invalidCode();
        }
        if (!"123456".equals(code) || !entry.employeeId.equals(employeeId)) {
            if (entry.failed < 4) {
                codes.put(key, new Entry(phone, purpose, entry.employeeId, entry.expiresAt, entry.failed + 1));
            }
            throw SmsVerificationService.invalidCode();
        }
        String token = "vrf_" + UUID.randomUUID();
        Instant expires = Instant.now().plusSeconds(600);
        tokens.put(token, new Entry(phone, purpose, employeeId, expires, 0));
        return new VerificationResult(token, expires);
    }

    @Override
    public synchronized void consumeVerificationToken(String token, String phone, String purpose, String employeeId) {
        Entry entry = tokens.remove(token);
        if (entry == null || !entry.expiresAt.isAfter(Instant.now()) || !entry.phone.equals(phone)
                || !entry.purpose.equals(purpose) || !entry.employeeId.equals(employeeId)) {
            throw SmsVerificationService.invalidCode();
        }
    }

    private record Entry(String phone, String purpose, String employeeId, Instant expiresAt, int failed) {}
    private record Quota(LocalDate day, int sent, Instant nextSend) {}
}
