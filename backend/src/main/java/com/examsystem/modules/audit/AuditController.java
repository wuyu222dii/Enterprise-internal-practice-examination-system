package com.examsystem.modules.audit;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.PageDto;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/admin/audit-logs")
@PreAuthorize("hasRole('ADMIN')")
public class AuditController {

    private final AuditService auditService;
    private final MetaFactory metaFactory;

    public AuditController(AuditService auditService, MetaFactory metaFactory) {
        this.auditService = auditService;
        this.metaFactory = metaFactory;
    }

    @GetMapping
    public ApiResponse<PageDto<Map<String, Object>>> listAuditLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String actionType,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId
    ) {
        var records = auditService.list(page, pageSize, actionType, targetType, targetId);
        auditService.log("audit.view", "AuditLog", null, null, Map.of("page", page, "count", records.items().size()), null);
        return ApiResponse.ok(records, metaFactory.build());
    }

    @GetMapping(value = "/export", produces = "application/json")
    public org.springframework.http.ResponseEntity<PageDto<Map<String, Object>>> export(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String actionType,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId
    ) {
        var records = auditService.list(page, pageSize, actionType, targetType, targetId);
        auditService.log("audit.export", "AuditLog", null, null,
                Map.of("page", page, "count", records.items().size()), null);
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=audit.json")
                .cacheControl(org.springframework.http.CacheControl.noStore()).body(records);
    }

    @GetMapping("/integrity")
    public ApiResponse<Map<String, Object>> verifyIntegrity() {
        var result = auditService.verifyIntegrity();
        auditService.log("audit.verify", "AuditLog", null, null, result, null);
        return ApiResponse.ok(result, metaFactory.build());
    }
}
