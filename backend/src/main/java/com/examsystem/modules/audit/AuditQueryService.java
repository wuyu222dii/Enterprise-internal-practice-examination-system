package com.examsystem.modules.audit;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.entity.AuditLog;
import com.examsystem.modules.audit.repository.AuditChainRepository;
import com.examsystem.modules.audit.repository.AuditLogRepository;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.Writer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class AuditQueryService {

    private static final int MAX_PAGE_SIZE = 500;

    private final AuditLogRepository auditLogRepository;
    private final AuditChainRepository chain;
    private final EntityManager entityManager;
    private final AuditService audit;

    public AuditQueryService(AuditLogRepository auditLogRepository, AuditChainRepository chain,
                             EntityManager entityManager, AuditService audit) {
        this.auditLogRepository = auditLogRepository;
        this.chain = chain;
        this.entityManager = entityManager;
        this.audit = audit;
    }

    public record AuditPage(List<Map<String, Object>> items, long total, int page, int pageSize, long snapshot) {}
    public record Filter(String actionType, String targetType, String targetId, long snapshot) {}

    public Filter filters(String actionType, String targetType, String targetId, Long snapshot) {
        // Viewing, verifying and exporting append records too. Pin the first query's upper bound.
        long head = chain.currentSequence();
        if (snapshot != null && (snapshot < 0 || snapshot > head)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "日志范围已失效，请重新筛选", 422);
        }
        return new Filter(blankToEmpty(actionType), blankToEmpty(targetType), blankToEmpty(targetId),
                snapshot == null ? head : snapshot);
    }

    public AuditPage view(int page, int pageSize, Filter filter) {
        AuditPage records = list(page, pageSize, filter);
        audit.log("audit.view", "AuditLog", null, null, Map.of("page", page, "count", records.items().size()), null);
        return records;
    }

    public AuditPage exportPage(Integer page, Integer pageSize, Filter filter) {
        if (page == null && pageSize == null) {
            return null;
        }
        return list(page == null ? 1 : page, pageSize == null ? 20 : pageSize, filter);
    }

    private AuditPage list(int page, int pageSize, Filter filter) {
        if (page < 1 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码必须为正数，每页 1 至 500 条", 422);
        }
        Page<AuditLog> result = auditLogRepository.search(filter.actionType(), filter.targetType(), filter.targetId(),
                filter.snapshot(), PageRequest.of(page - 1, pageSize));
        List<Map<String, Object>> items = result.getContent().stream().map(this::toDto).toList();
        return new AuditPage(items, result.getTotalElements(), page, pageSize, filter.snapshot());
    }

    @Transactional(readOnly = true)
    public long writeExport(Filter filter, AuditPage singlePage, Writer writer) throws IOException {
        if (singlePage != null) {
            writer.write(JsonHelper.toJson(singlePage));
            writer.flush();
            return singlePage.items().size();
        }
        long count = 0;
        try (var rows = auditLogRepository.streamForExport(filter.actionType(), filter.targetType(),
                filter.targetId(), filter.snapshot())) {
            writer.write("{\"items\":[");
            var iterator = rows.iterator();
            while (iterator.hasNext()) {
                AuditLog entry = iterator.next();
                if (count++ > 0) {
                    writer.write(',');
                }
                writer.write(JsonHelper.toJson(toDto(entry)));
                entityManager.detach(entry);
            }
            writer.write("],\"total\":" + count + ",\"snapshot\":" + filter.snapshot() + "}");
            writer.flush();
        }
        return count;
    }

    // A successful download is recorded after the read-only cursor has closed.
    public void recordExport(Filter filter, AuditPage singlePage, long count) {
        audit.log("audit.export", "AuditLog", null, null, Map.of(
                "snapshot", filter.snapshot(), "actionType", filter.actionType(), "targetType", filter.targetType(),
                "targetId", filter.targetId(), "count", count,
                "page", singlePage == null ? "all" : singlePage.page()), null);
    }

    public Map<String, Object> verifyIntegrity() {
        var result = audit.verifyIntegrity();
        audit.log("audit.verify", "AuditLog", null, null, result, null);
        return result;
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
        dto.put("requestId", log.getRequestId());
        dto.put("chainSeq", log.getChainSeq());
        if ("OutageEvent".equals(log.getTargetType()) && !SecurityUtils.requirePrincipal().isHasOutageDisposition()) {
            // Omit all three restricted fields, including a nullable reason.
            return dto;
        }
        dto.put("reason", log.getReason());
        if (log.getBeforeJson() != null && !log.getBeforeJson().isBlank()) {
            dto.put("before", JsonHelper.parse(log.getBeforeJson()));
        }
        if (log.getAfterJson() != null && !log.getAfterJson().isBlank()) {
            dto.put("after", JsonHelper.parse(log.getAfterJson()));
        }
        return dto;
    }
}
