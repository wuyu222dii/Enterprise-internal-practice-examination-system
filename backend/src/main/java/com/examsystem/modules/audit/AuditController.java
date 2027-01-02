package com.examsystem.modules.audit;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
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

    private final AuditQueryService queries;
    private final MetaFactory metaFactory;

    public AuditController(AuditQueryService queries, MetaFactory metaFactory) {
        this.queries = queries;
        this.metaFactory = metaFactory;
    }

    @GetMapping
    public ApiResponse<AuditQueryService.AuditPage> listAuditLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long snapshot,
            @RequestParam(required = false) String actionType,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId
    ) {
        var filters = queries.filters(actionType, targetType, targetId, snapshot);
        return ApiResponse.ok(queries.view(page, pageSize, filters), metaFactory.build());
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
        var filters = queries.filters(actionType, targetType, targetId, snapshot);
        var singlePage = queries.exportPage(page, pageSize, filters);
        response.setContentType("application/json");
        response.setHeader("Content-Disposition", "attachment; filename=audit.json");
        response.setHeader("Cache-Control", "no-store");
        var writer = new BufferedWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8));
        long count = queries.writeExport(filters, singlePage, writer);
        queries.recordExport(filters, singlePage, count);
    }

    @GetMapping("/integrity")
    public ApiResponse<Map<String, Object>> verifyIntegrity() {
        return ApiResponse.ok(queries.verifyIntegrity(), metaFactory.build());
    }
}
