package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.dto.PublishRequest;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class ExamPublicationService {

    private final ExamMakeupService makeup;
    private final ExamRepository examRepository;
    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final QuestionService questionService;
    private final AuditService auditService;
    private final ExamPublicationValidator validator;
    private final ExamAccess access;
    private final ExamSnapshotWriter snapshots;

    public ExamPublicationService(
            ExamMakeupService makeup,
            ExamRepository examRepository,
            EmployeeRepository employeeRepository,
            DepartmentRepository departmentRepository,
            QuestionService questionService,
            AuditService auditService,
            ExamPublicationValidator validator,
            ExamAccess access,
            ExamSnapshotWriter snapshots
    ) {
        this.makeup = makeup;
        this.examRepository = examRepository;
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.questionService = questionService;
        this.auditService = auditService;
        this.validator = validator;
        this.access = access;
        this.snapshots = snapshots;
    }

    private record Publication(List<Map<String, Object>> lines, ExamRoster roster, Map<String, Object> preview,
                               List<ExamMakeupService.Reused> reused, String reason, String token) {}

    @Transactional
    public Map<String, Object> preflight(String id, PublishRequest request) {
        SecurityUtils.requireAdmin();
        Exam exam = access.lockExam(id);
        Publication prepared = prepare(exam, JsonHelper.toMap(exam.getWizardConfig()), request);
        exam.setPreviewToken(Boolean.TRUE.equals(prepared.preview.get("ready")) ? prepared.token : null);
        return prepared.preview;
    }

    private Publication prepare(Exam exam, Map<String, Object> config, PublishRequest request) {
        if (!Exam.DRAFT.equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅草稿状态可发布", 422);
        }
        var rules = ExamConfig.section(config, "rules");
        var ruleLines = resolveRuleLines(rules);
        var settings = ExamConfig.section(config, "assignments");
        ExamRoster roster = resolveAssignees(settings);
        List<Map<String, Object>> issues = new ArrayList<>();
        if (exam.getMakeupOf() != null && (!"selected".equals(settings.get("mode"))
                || !ExamConfig.stringList(settings.get("departmentIds")).isEmpty())) {
            issues.add(validator.issue("EXM_INVALID_ASSIGNMENTS", "补考须从原考试未达标名单中选择员工"));
        }
        if (!roster.invalid().isEmpty()) {
            issues.add(validator.issue("EXM_INVALID_ASSIGNMENTS", "请移除无效或已停用的人员和部门"));
        }
        String reason = request != null && request.reuseReason() != null ? request.reuseReason().strip() : "";
        boolean confirmed = request != null && request.reuseConfirmed();
        if (confirmed && (reason.isBlank() || reason.length() > 500)) {
            issues.add(validator.issue("EXM_REUSE_REASON", "确认复用已公开题目须提供 1 至 500 字的理由"));
        }
        var reused = makeup.check(exam, roster.members().stream().map(ExamRoster.Member::employeeId).toList(),
                ruleLines, confirmed && !reason.isBlank(), issues);
        var preview = validator.validatePublication(exam, config, ruleLines, roster.members().size(), issues);
        preview.put("assignees", roster.members());
        preview.put("invalidAssignees", roster.invalid());
        preview.put("duplicateAssignees", roster.duplicate());
        preview.put("reusedQuestions", reused);
        // Bind confirmation to the actual roster, published pool, draft and reviewer, not just their counts.
        var content = List.of(SecurityUtils.getCurrentEmployeeId(), exam.getId(), exam.getWizardConfig(),
                Objects.toString(exam.getTitle(), ""), Objects.toString(exam.getDescription(), ""),
                roster.members(), ruleLines, reused, confirmed, confirmed ? reason : "");
        String token;
        try {
            byte[] bytes = JsonHelper.toJson(content).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            token = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        preview.put("previewToken", token);
        return new Publication(ruleLines, roster, preview, reused, confirmed ? reason : "", token);
    }

    @Transactional
    public void publishExam(String id, PublishRequest request) {
        SecurityUtils.requireAdmin();
        Exam exam = access.lockExam(id);
        // Use the same lock as department moves and employee updates until the roster is frozen.
        departmentRepository.lockOrganization();
        Map<String, Object> config = JsonHelper.toMap(exam.getWizardConfig());
        Publication prepared = prepare(exam, config, request);
        String previous = exam.getPreviewToken();
        String expected = request == null && exam.getMakeupOf() == null ? previous
                : request == null ? null : request.previewToken();
        if (previous != null && (!previous.equals(expected) || !previous.equals(prepared.token))) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "名单、题池或配置有变化，请重新预检并确认", 409);
        }
        if (previous == null || !Boolean.TRUE.equals(prepared.preview.get("ready"))) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请先完成发布预检", 422);
        }
        List<Map<String, Object>> ruleLines = prepared.lines;
        var assignees = prepared.roster.members();
        exam.setPreviewToken(null);
        if (!prepared.reason.isBlank() && !prepared.reused.isEmpty()) {
            auditService.log("exam.reuse.confirm", "Exam", id, null, Map.of(
                    "rootExamId", exam.getMakeupOf(),
                    "questionVersionIds", prepared.reused.stream().map(ExamMakeupService.Reused::versionId).toList()),
                    prepared.reason);
        }
        ExamPublishedVersion version = snapshots.freeze(exam, config, ruleLines, assignees);
        auditService.log("exam.snapshot", "Exam", id, null, Map.of("publishedVersionId", version.getId(),
                "assignees", assignees.size(), "rules", ruleLines.size(),
                "candidates", ruleLines.stream().mapToInt(line -> ExamConfig.stringList(line.get("candidateVersionIds")).size()).sum()), null);
        exam.setPublishedVersionId(version.getId());
        exam.setLifecycle(Exam.OPEN_FOR_ATTEMPT);
        if (exam.getExamCode() == null || exam.getExamCode().isBlank()) {
            exam.setExamCode(allocateExamCode());
        }
        examRepository.save(exam);
        auditService.log(
                "exam.publish",
                "Exam",
                id,
                Map.of("lifecycle", Exam.DRAFT),
                Map.of("lifecycle", exam.getLifecycle(), "publishedVersionId", version.getId()),
                null
        );
    }

    /**
     * Random-draw rule lines, or a single line that takes every active item in a composed bank.
     */
    private List<Map<String, Object>> resolveRuleLines(Map<String, Object> rules) {
        boolean fixed = "fixedBank".equals(rules.get("paperMode"));
        List<Map<String, Object>> lines;
        if (fixed) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("bankId", rules.get("fixedBankId"));
            line.put("scorePerQuestion", rules.getOrDefault("scorePerQuestion", 1));
            line.put("selection", "all");
            lines = List.of(line);
        } else {
            lines = ExamConfig.mapList(rules.get("ruleLines"));
        }
        if (lines.size() > 50) return List.of();
        for (Map<String, Object> line : lines) {
            String bankId = ExamConfig.stringValue(line.get("bankId"));
            List<String> pool = bankId == null || bankId.isBlank() ? List.of() :
                    questionService.findCandidateVersionIds(bankId, ExamConfig.stringValue(line.get("type")),
                            ExamConfig.stringValue(line.get("categoryId")), ExamConfig.stringValue(line.get("knowledgePointId")),
                            ExamConfig.stringValue(line.get("difficulty")));
            // Freeze exactly the IDs validated for this publication, never a client-provided pool.
            line.put("candidateVersionIds", pool);
            if (fixed) line.put("drawCount", pool.size());
            else line.remove("selection");
        }
        return lines;
    }

    private ExamRoster resolveAssignees(Map<String, Object> settings) {
        String mode = ExamConfig.stringValue(settings.get("mode"));
        boolean all = "allActive".equals(mode);
        if (!all && !"selected".equals(mode) && !"byDepartment".equals(mode)) {
            return new ExamRoster(List.of(), Set.of(), Set.of());
        }
        return ExamRoster.expand(departmentRepository.findAll(), employeeRepository.findByStatusOrderByEmployeeNoAsc("active"),
                all, ExamConfig.stringList(settings.get("employeeIds")), ExamConfig.stringList(settings.get("employeeNos")),
                ExamConfig.stringList(settings.get("departmentIds")));
    }

    private String allocateExamCode() {
        for (int i = 0; i < 32; i++) {
            String code = IdGenerator.examCode();
            if (!examRepository.existsByExamCode(code)) {
                return code;
            }
        }
        throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "无法生成唯一考试码", 500);
    }
}
