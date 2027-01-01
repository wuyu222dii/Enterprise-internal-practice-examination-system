package com.examsystem.modules.audit;

import com.examsystem.common.IdGenerator;
import com.examsystem.security.EmployeePrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.sql.Timestamp;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.LogSanitizer;
import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.RequestContext;
import com.examsystem.modules.audit.entity.AuditLog;
import com.examsystem.modules.audit.repository.AuditLogRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.Writer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class AuditService {

    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final AuditLogRepository auditLogRepository;
    private final JdbcTemplate jdbc;
    @PersistenceContext
    private EntityManager entityManager;

    public AuditService(AuditLogRepository auditLogRepository, JdbcTemplate jdbc) {
        this.auditLogRepository = auditLogRepository;
        this.jdbc = jdbc;
    }

    @Transactional
    public void log(String actionType, String targetType, String targetId, Object before, Object after, String reason) {
        EmployeePrincipal actor = SecurityUtils.getCurrentPrincipal();
        append(actor == null ? null : actor.getEmployeeId(), actor == null ? "system" : actor.isAdmin() ? "admin" : "employee",
                actionType, targetType, targetId, before, after, "success", reason);
    }

    @Transactional
    public void logAs(String actorId, String actorRole, String actionType, String targetType, String targetId,
                      String outcome, String reason) {
        append(actorId, actorRole, actionType, targetType, targetId, null, null, outcome, reason);
    }

    @org.springframework.context.event.EventListener
    @Transactional
    public void onRestore(org.springframework.boot.context.event.ApplicationReadyEvent event) {
        String id = event.getApplicationContext().getEnvironment().getProperty("EXAM_RESTORE_ID");
        if (id == null || id.isBlank()) return;
        if (!id.matches("restore_[0-9a-f]{16}")) throw new IllegalArgumentException("Invalid EXAM_RESTORE_ID");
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
        var head = jdbc.queryForMap("SELECT last_seq, last_hash FROM audit_chain_state WHERE id=1 FOR UPDATE");
        long nextSeq = ((Number) head.get("last_seq")).longValue() + 1;
        String prevHash = blankToEmpty((String) head.get("last_hash"));
        log.setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        log.setChainSeq(nextSeq);
        log.setPrevHash(prevHash.isEmpty() ? null : prevHash);
        log.setContentHash(computeContentHash(log, prevHash));
        entityManager.persist(log);
        jdbc.update("UPDATE audit_chain_state SET last_seq=?, last_hash=? WHERE id=1", nextSeq, log.getContentHash());
    }

    public record AuditPage(List<Map<String, Object>> items, long total, int page, int pageSize, long snapshot) {}
    public record Filter(String actionType, String targetType, String targetId, long snapshot) {}

    public Filter filters(String actionType, String targetType, String targetId, Long snapshot) {
        // Viewing, verifying and exporting append records too. Pin the first query's upper bound.
        long head = jdbc.queryForObject("SELECT last_seq FROM audit_chain_state WHERE id=1", Long.class);
        if (snapshot != null && (snapshot < 0 || snapshot > head)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "日志范围已失效，请重新筛选", 422);
        }
        return new Filter(blankToEmpty(actionType), blankToEmpty(targetType), blankToEmpty(targetId),
                snapshot == null ? head : snapshot);
    }

    public AuditPage list(int page, int pageSize, Filter filter) {
        if (page < 1 || pageSize < 1 || pageSize > 500) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码必须为正数，每页 1 至 500 条", 422);
        }
        Page<AuditLog> result = auditLogRepository.search(filter.actionType(), filter.targetType(), filter.targetId(),
                filter.snapshot(), PageRequest.of(page - 1, pageSize));
        List<Map<String, Object>> items = result.getContent().stream().map(this::toDto).toList();
        return new AuditPage(items, result.getTotalElements(), page, pageSize, filter.snapshot());
    }

    @Transactional(readOnly = true)
    public long exportAll(Filter filter, Writer writer) throws IOException {
        long count = 0;
        try (var rows = auditLogRepository.streamForExport(filter.actionType(), filter.targetType(),
                filter.targetId(), filter.snapshot())) {
            writer.write("{\"items\":[");
            var iterator = rows.iterator();
            while (iterator.hasNext()) {
                AuditLog entry = iterator.next();
                if (count++ > 0) writer.write(',');
                writer.write(JsonHelper.toJson(toDto(entry)));
                entityManager.detach(entry);
            }
            writer.write("],\"total\":" + count + ",\"snapshot\":" + filter.snapshot() + "}");
            writer.flush();
        }
        return count;
    }

    @Transactional
    public Map<String, Object> verifyIntegrity() {
        var state = jdbc.queryForMap("SELECT * FROM audit_chain_state WHERE id=1 FOR UPDATE");
        List<AuditLog> chain = auditLogRepository.findByChainSeqIsNotNullOrderByChainSeqAsc();
        String expectedPrev = blankToEmpty((String) state.get("anchor_hash"));
        long seq = ((Number) state.get("retained_after")).longValue();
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
        if (seq != ((Number) state.get("last_seq")).longValue()
                || !expectedPrev.equals(blankToEmpty((String) state.get("last_hash")))) {
            return integrityResult(false, chain.size(), null, "日志尾记录不匹配");
        }
        return integrityResult(true, chain.size(), null, chain.isEmpty() ? "暂无已链接审计记录" : "哈希链完整");
    }

    @Transactional
    public void expireBefore(Instant cutoff) {
        Timestamp limit = Timestamp.from(cutoff);
        if (jdbc.queryForList("SELECT id FROM audit_logs WHERE occurred_at < ? LIMIT 1", limit).isEmpty()) return;
        if (!Boolean.TRUE.equals(verifyIntegrity().get("valid"))) {
            throw new IllegalStateException("审计校验未通过，已停止清理");
        }
        // Only a contiguous expired prefix may be removed. Retain its last hash as the new anchor.
        var last = jdbc.queryForList("""
                SELECT chain_seq, content_hash FROM audit_logs WHERE occurred_at < ?
                AND chain_seq < COALESCE((SELECT MIN(chain_seq) FROM audit_logs WHERE occurred_at >= ?), 9223372036854775807)
                ORDER BY chain_seq DESC LIMIT 1
                """, limit, limit);
        if (last.isEmpty()) return;
        var anchor = last.get(0);
        int deleted = jdbc.update("DELETE FROM audit_logs WHERE chain_seq <= ?", anchor.get("chain_seq"));
        jdbc.update("UPDATE audit_chain_state SET retained_after=?, anchor_hash=? WHERE id=1",
                anchor.get("chain_seq"), anchor.get("content_hash"));
        log("retention.audit", "AuditLog", null, null, Map.of("deleted", deleted), "到期归档边界");
    }

    private Map<String, Object> integrityResult(boolean valid, int checkedCount, String firstBrokenId, String message) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("valid", valid);
        dto.put("checkedCount", checkedCount);
        dto.put("unlinkedCount", jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE chain_seq IS NULL", Long.class));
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
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("无法序列化审计摘要", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String blankToEmpty(String value) {
        return value == null || value.isBlank() ? "" : value;
    }

    private Map<String, Object> toDto(AuditLog log) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", log.getId());
        dto.put("occurredAt", log.getOccurredAt());
        dto.put("actorEmployeeId", log.getActorEmployeeId());
        dto.put("actorRole", log.getActorRole());
        dto.put("outcome", log.getOutcome());
        dto.put("clientIp", log.getClientIp());
        dto.put("actionType", log.getActionType());
        dto.put("targetType", log.getTargetType());
        dto.put("targetId", log.getTargetId());
        dto.put("reason", log.getReason());
        dto.put("requestId", log.getRequestId());
        dto.put("chainSeq", log.getChainSeq());
        if ("OutageEvent".equals(log.getTargetType()) && !SecurityUtils.requirePrincipal().isHasOutageDisposition()) {
            dto.remove("reason");
            return dto;
        }
        if (log.getBeforeJson() != null && !log.getBeforeJson().isBlank()) {
            dto.put("before", JsonHelper.parse(log.getBeforeJson()));
        }
        if (log.getAfterJson() != null && !log.getAfterJson().isBlank()) {
            dto.put("after", JsonHelper.parse(log.getAfterJson()));
        }
        return dto;
    }
}
