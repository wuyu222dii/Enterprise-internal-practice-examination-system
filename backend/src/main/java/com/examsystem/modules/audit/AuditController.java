package com.examsystem.modules.audit;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.JsonHelper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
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
    public ApiResponse<AuditService.AuditPage> listAuditLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long snapshot,
            @RequestParam(required = false) String actionType,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId
    ) {
        var filters = auditService.filters(actionType, targetType, targetId, snapshot);
        var records = auditService.list(page, pageSize, filters);
        auditService.log("audit.view", "AuditLog", null, null, Map.of("page", page, "count", records.items().size()), null);
        return ApiResponse.ok(records, metaFactory.build());
    }

    @GetMapping(value = "/export", produces = "application/json")
    public void export(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize,
            @RequestParam(required = false) Long snapshot,
            @RequestParam(required = false) String actionType,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            HttpServletResponse response
    ) throws IOException {
        var filters = auditService.filters(actionType, targetType, targetId, snapshot);
        var singlePage = page == null && pageSize == null ? null :
                auditService.list(page == null ? 1 : page, pageSize == null ? 20 : pageSize, filters);
        response.setContentType("application/json");
        response.setHeader("Content-Disposition", "attachment; filename=audit.json");
        response.setHeader("Cache-Control", "no-store");
        var writer = new BufferedWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8));
        long count;
        if (singlePage == null) {
            count = auditService.exportAll(filters, writer);
        } else {
            writer.write(JsonHelper.toJson(singlePage));
            writer.flush();
            count = singlePage.items().size();
        }
        auditService.log("audit.export", "AuditLog", null, null, Map.of(
                "snapshot", filters.snapshot(), "actionType", filters.actionType(), "targetType", filters.targetType(),
                "targetId", filters.targetId(), "count", count, "page", singlePage == null ? "all" : singlePage.page()), null);
    }

    @GetMapping("/integrity")
    public ApiResponse<Map<String, Object>> verifyIntegrity() {
        var result = auditService.verifyIntegrity();
        auditService.log("audit.verify", "AuditLog", null, null, result, null);
        return ApiResponse.ok(result, metaFactory.build());
    }
}
