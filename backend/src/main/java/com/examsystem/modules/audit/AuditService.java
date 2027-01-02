package com.examsystem.modules.audit;

import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.LogSanitizer;
import com.examsystem.common.RequestContext;
import com.examsystem.modules.audit.entity.AuditLog;
import com.examsystem.modules.audit.repository.AuditChainRepository;
import com.examsystem.modules.audit.repository.AuditLogRepository;
import com.examsystem.security.EmployeePrincipal;
import com.examsystem.security.SecurityUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityManager;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class AuditService {

    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final AuditLogRepository auditLogRepository;
    private final AuditChainRepository chainRepository;
    private final EntityManager entityManager;

    public AuditService(AuditLogRepository auditLogRepository, AuditChainRepository chainRepository,
                        EntityManager entityManager) {
        this.auditLogRepository = auditLogRepository;
        this.chainRepository = chainRepository;
        this.entityManager = entityManager;
    }

    @Transactional
    public void log(String actionType, String targetType, String targetId, Object before, Object after, String reason) {
        EmployeePrincipal actor = SecurityUtils.getCurrentPrincipal();
        String actorRole = actor == null ? "system" : actor.isAdmin() ? "admin" : "employee";
        append(actor == null ? null : actor.getEmployeeId(), actorRole, actionType, targetType, targetId,
                before, after, "success", reason);
    }

    @Transactional
    public void logAs(String actorId, String actorRole, String actionType, String targetType, String targetId,
                      String outcome, String reason) {
        append(actorId, actorRole, actionType, targetType, targetId, null, null, outcome, reason);
    }

    @EventListener
    @Transactional
    public void onRestore(ApplicationReadyEvent event) {
        String id = event.getApplicationContext().getEnvironment().getProperty("EXAM_RESTORE_ID");
        if (id == null || id.isBlank()) {
            return;
        }
        if (!id.matches("restore_[0-9a-f]{16}")) {
            throw new IllegalArgumentException("Invalid EXAM_RESTORE_ID");
        }
        if (!Boolean.TRUE.equals(verifyIntegrity().get("valid"))) {
            throw new IllegalStateException("恢复的审计日志校验未通过");
        }
        if (auditLogRepository.search("data.restore", "Database", id, Long.MAX_VALUE, PageRequest.of(0, 1)).isEmpty()) {
            log("data.restore", "Database", id, null, Map.of("chainVerified", true), "运维恢复后首次启动");
        }
    }

    private void append(String actorId, String actorRole, String actionType, String targetType, String targetId,
                        Object before, Object after, String outcome, String reason) {
        AuditLog log = new AuditLog();
        log.setId(IdGenerator.newId("aud"));
        log.setActorEmployeeId(actorId);
        log.setActorRole(actorRole);
        log.setOutcome(outcome);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            log.setClientIp(attrs.getRequest().getRemoteAddr());
        }
        log.setActionType(actionType);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        if (before != null) {
            log.setBeforeJson(JsonHelper.toJson(LogSanitizer.redact(before)));
        }
        if (after != null) {
            log.setAfterJson(JsonHelper.toJson(LogSanitizer.redact(after)));
        }
        log.setReason(LogSanitizer.redactText(reason));
        log.setRequestId(RequestContext.getRequestId() == null ? IdGenerator.requestId() : RequestContext.getRequestId());

        // Finish redaction and serialization before blocking other writers on the chain head.
        var head = chainRepository.lockState();
        long nextSeq = head.lastSeq() + 1;
        String prevHash = blankToEmpty(head.lastHash());
        log.setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        log.setChainSeq(nextSeq);
        log.setPrevHash(prevHash.isEmpty() ? null : prevHash);
        log.setContentHash(computeContentHash(log, prevHash));
        entityManager.persist(log);
        chainRepository.advance(nextSeq, log.getContentHash());
    }

    @Transactional
    public Map<String, Object> verifyIntegrity() {
        var state = chainRepository.lockState();
        List<AuditLog> chain = auditLogRepository.findByChainSeqIsNotNullOrderByChainSeqAsc();
        String expectedPrev = blankToEmpty(state.anchorHash());
        long seq = state.retainedAfter();
        for (AuditLog log : chain) {
            String actualPrev = blankToEmpty(log.getPrevHash());
            if (log.getChainSeq() != ++seq || !expectedPrev.equals(actualPrev)) {
                return integrityResult(false, chain.size(), log.getId(), "哈希链前驱不匹配，日志只读，禁止修复原记录");
            }
            String expectedHash = computeContentHash(log, actualPrev);
            if (log.getContentHash() == null || !expectedHash.equals(log.getContentHash())) {
                return integrityResult(false, chain.size(), log.getId(), "内容哈希校验失败，日志只读，禁止修复原记录");
            }
            expectedPrev = blankToEmpty(log.getContentHash());
        }
        if (seq != state.lastSeq()
                || !expectedPrev.equals(blankToEmpty(state.lastHash()))) {
            return integrityResult(false, chain.size(), null, "日志尾记录不匹配");
        }
        return integrityResult(true, chain.size(), null, chain.isEmpty() ? "暂无已链接审计记录" : "哈希链完整");
    }

    @Transactional
    public void expireBefore(Instant cutoff) {
        if (!chainRepository.hasExpired(cutoff)) {
            return;
        }
        if (!Boolean.TRUE.equals(verifyIntegrity().get("valid"))) {
            throw new IllegalStateException("审计校验未通过，已停止清理");
        }
        int deleted = chainRepository.expirePrefix(cutoff);
        if (deleted > 0) {
            log("retention.audit", "AuditLog", null, null, Map.of("deleted", deleted), "到期归档边界");
        }
    }

    private Map<String, Object> integrityResult(boolean valid, int checkedCount, String firstBrokenId, String message) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("valid", valid);
        dto.put("checkedCount", checkedCount);
        dto.put("unlinkedCount", chainRepository.countUnlinked());
        dto.put("firstBrokenId", firstBrokenId);
        dto.put("message", message);
        dto.put("repairAllowed", false);
        return dto;
    }

    private static String computeContentHash(AuditLog log, String prevHash) {
        String payload = String.join("|",
                log.getChainSeq() != null ? log.getChainSeq().toString() : "",
                blankToEmpty(log.getId()),
                blankToEmpty(log.getActorEmployeeId()),
                blankToEmpty(log.getActionType()),
                blankToEmpty(log.getTargetType()),
                blankToEmpty(log.getTargetId()),
                blankToEmpty(log.getReason()),
                blankToEmpty(log.getRequestId()),
                blankToEmpty(prevHash)
        );
        try {
            // Keep validation compatible with the original payload for pre-V15 entries.
            if (log.getActorRole() != null) {
                payload = CANONICAL.writeValueAsString(Arrays.asList(log.getChainSeq(), log.getId(),
                        log.getActorEmployeeId(), log.getActorRole(), log.getOccurredAt().toString(), log.getClientIp(),
                        log.getActionType(), log.getTargetType(), log.getTargetId(), log.getOutcome(),
                        JsonHelper.parse(log.getBeforeJson()), JsonHelper.parse(log.getAfterJson()),
                        log.getReason(), log.getRequestId(), prevHash));
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法序列化审计摘要", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String blankToEmpty(String value) {
        return value == null || value.isBlank() ? "" : value;
    }
}
