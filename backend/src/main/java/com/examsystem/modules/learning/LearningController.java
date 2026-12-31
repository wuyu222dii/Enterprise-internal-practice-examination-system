package com.examsystem.modules.learning;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.security.SecurityUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class LearningController {
    private final LearningService reports;
    private final MetaFactory meta;

    public LearningController(LearningService reports, MetaFactory meta) {
        this.reports = reports;
        this.meta = meta;
    }

    @GetMapping("/practice/report")
    public ApiResponse<Map<String, Object>> personal() {
        return ApiResponse.ok(reports.personal(SecurityUtils.requirePrincipal().getEmployeeId()), meta.build());
    }

    @GetMapping("/admin/learning/summary")
    public ApiResponse<Map<String, Object>> summary(@RequestParam(required = false) String month) {
        SecurityUtils.requireAdmin();
        return ApiResponse.ok(reports.summary(month), meta.build());
    }
}
