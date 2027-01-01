package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.common.PaperHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.dto.SaveAnswerRequest;
import com.examsystem.modules.exam.dto.SaveAnswerResponse;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAnswer;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPaperItem;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.entity.ExamDescriptionRevision;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.entity.ExamRuleLine;
import com.examsystem.modules.exam.repository.ExamAnswerRepository;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamDescriptionRevisionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ConcurrentLruCache;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Service
public class ExamService {

    private static final int MAX_ASSIGNEES = 2000;
    private static final String EMPLOYEE_EXAM_NOT_FOUND = "未找到可参加的考试";

    @PersistenceContext
    private EntityManager entityManager;

    private final ExamMakeupService makeup;
    private final ExamAttentionService attention;
    private final ExamScores examScores;
    private final IdempotencyService idempotencyService;
    private final ExamRepository examRepository;
    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamRuleLineRepository ruleLineRepository;
    // Published pools are immutable. Share only the candidate IDs and rules, never an employee's draw.
    private final ConcurrentLruCache<String, List<DrawRule>> publishedRules =
            new ConcurrentLruCache<>(4, this::loadDrawRules);
    private final ExamAssignmentRepository assignmentRepository;
    private final ExamAttemptRepository attemptRepository;
    private final ExamPaperItemRepository paperItemRepository;
    private final ExamAnswerRepository answerRepository;
    private final ExamResultRepository resultRepository;
    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final QuestionService questionService;
    private final ScoringService scoringService;
    private final AuditService auditService;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamDescriptionRevisionRepository descriptionRevisionRepository;
    private final String portalBaseUrl;

    public ExamService(
            ExamMakeupService makeup,
            ExamAttentionService attention,
            ExamScores examScores,
            IdempotencyService idempotencyService,
            ExamRepository examRepository,
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamRuleLineRepository ruleLineRepository,
            ExamAssignmentRepository assignmentRepository,
            ExamAttemptRepository attemptRepository,
            ExamPaperItemRepository paperItemRepository,
            ExamAnswerRepository answerRepository,
            ExamResultRepository resultRepository,
            EmployeeRepository employeeRepository,
            DepartmentRepository departmentRepository,
            QuestionService questionService,
            ScoringService scoringService,
            AuditService auditService,
            ExamLifecycleSupport lifecycleSupport,
            ExamDescriptionRevisionRepository descriptionRevisionRepository,
            @Value("${exam.portal.base-url:http://localhost:5174}") String portalBaseUrl
    ) {
        this.makeup = makeup;
        this.attention = attention;
        this.examScores = examScores;
        this.idempotencyService = idempotencyService;
        this.examRepository = examRepository;
        this.publishedVersionRepository = publishedVersionRepository;
        this.ruleLineRepository = ruleLineRepository;
        this.assignmentRepository = assignmentRepository;
        this.attemptRepository = attemptRepository;
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.resultRepository = resultRepository;
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.questionService = questionService;
        this.scoringService = scoringService;
        this.auditService = auditService;
        this.lifecycleSupport = lifecycleSupport;
        this.descriptionRevisionRepository = descriptionRevisionRepository;
        this.portalBaseUrl = portalBaseUrl.endsWith("/")
                ? portalBaseUrl.substring(0, portalBaseUrl.length() - 1)
                : portalBaseUrl;
    }

    public PageDto<Map<String, Object>> listAdminExams(int page, int pageSize, String keyword) {
        SecurityUtils.requireAdmin();
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码须大于零，每页上限 100 条", 422);
        }
        Page<Exam> result = examRepository.findByTitleContainingIgnoreCaseOrExamCodeContainingIgnoreCaseOrderByCreatedAtDescIdAsc(
                keyword, keyword, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(this::adminExamToDto).toList(),
                result.getTotalElements(), page, pageSize);
    }

    @Transactional
    public Map<String, Object> createExam(Map<String, Object> body) {
        SecurityUtils.requireAdmin();
        Exam exam = new Exam();
        exam.setId(IdGenerator.newId("exm"));
        exam.setTitle(Objects.toString(body.get("title"), "未命名考试"));
        exam.setDescription(stringValue(body.get("description")));
        exam.setResultLocked(false);
        exam.setWizardConfig("{}");
        exam.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        examRepository.save(exam);
        auditService.log("exam.create", "Exam", exam.getId(), null, Map.of("lifecycle", "draft"), null);
        return examToDto(exam);
    }

    public Map<String, Object> getAdminExam(String id) {
        SecurityUtils.requireAdmin();
        Exam exam = getExam(id);
        Map<String, Object> dto = adminExamToDto(exam);
        if ("draft".equals(exam.getLifecycle())) {
            dto.put("wizardConfig", JsonHelper.toMap(exam.getWizardConfig()));
        }
        return dto;
    }

    private Map<String, Object> adminExamToDto(Exam exam) {
        Map<String, Object> dto = examToDto(exam);
        if (exam.getMakeupOf() != null) dto.put("makeupOf", exam.getMakeupOf());
        if (exam.getPublishedVersionId() != null) {
            boolean missingPool = !hasSnapshot(exam.getPublishedVersionId());
            boolean missingScore = examScores.passingScore(exam) == null;
            dto.put("reviewRequired", missingPool || missingScore);
            if (missingPool || missingScore) {
                dto.put("reviewReason", (missingPool ? "缺少发布时题池快照。" : "")
                        + (missingScore ? "缺少有效及格分。" : "") + "请核对发布记录，新开卷已暂停。");
            }
        }
        return dto;
    }

    private Exam lockExam(String id) {
        return examRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    @Transactional
    public void patchExam(String id, Map<String, Object> body) {
        SecurityUtils.requireAdmin();
        Exam exam = lockExam(id);
        boolean published = exam.getPublishedVersionId() != null && !"draft".equals(exam.getLifecycle());
        if (published) {
            for (String key : body.keySet()) {
                if (!"description".equals(key)) {
                    throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "已发布考试仅允许修订考试说明", 422);
                }
            }
            if (!body.containsKey("description")) {
                return;
            }
            String next = body.get("description") != null ? String.valueOf(body.get("description")) : null;
            String previous = exam.getDescription();
            if (Objects.equals(previous, next)) {
                return;
            }
            if (!descriptionRevisionRepository.existsByExamId(id) && previous != null) {
                saveDescriptionRevision(id, previous);
            }
            exam.setDescription(next);
            examRepository.save(exam);
            saveDescriptionRevision(id, next);
            auditService.log(
                    "exam.description.revise",
                    "Exam",
                    id,
                    Map.of("description", previous == null ? "" : previous),
                    Map.of("description", next == null ? "" : next),
                    null
            );
            return;
        }
        if (body.containsKey("title")) {
            exam.setTitle(Objects.toString(body.get("title"), "未命名考试"));
        }
        if (body.containsKey("description")) {
            exam.setDescription(body.get("description") != null ? String.valueOf(body.get("description")) : null);
        }
        examRepository.save(exam);
    }

    public List<Map<String, Object>> listDescriptionRevisions(String id) {
        SecurityUtils.requireAdmin();
        getExam(id);
        return descriptionRevisionRepository.findByExamIdOrderByCreatedAtDesc(id).stream()
                .map(revision -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", revision.getId());
                    row.put("body", revision.getBody());
                    row.put("actorEmployeeId", revision.getActorEmployeeId());
                    row.put("createdAt", revision.getCreatedAt());
                    return row;
                })
                .toList();
    }

    private void saveDescriptionRevision(String examId, String body) {
        ExamDescriptionRevision revision = new ExamDescriptionRevision();
        revision.setId(IdGenerator.newId("edr"));
        revision.setExamId(examId);
        revision.setBody(body);
        revision.setActorEmployeeId(SecurityUtils.getCurrentEmployeeId());
        revision.setCreatedAt(Instant.now());
        descriptionRevisionRepository.save(revision);
    }

    @Transactional
    public void updateWizardStep(String id, String step, Map<String, Object> body) {
        SecurityUtils.requireAdmin();
        Exam exam = lockExam(id);
        if (!"draft".equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅草稿状态可编辑向导", 422);
        }

        Map<String, Object> config = new LinkedHashMap<>(JsonHelper.toMap(exam.getWizardConfig()));
        String normalizedStep = normalizeWizardStep(step);
        switch (normalizedStep) {
            case "basic" -> {
                applyBasicWizardData(exam, body);
                config.put("basic", body);
            }
            case "rules" -> config.put("rules", body);
            case "assignments" -> config.put("assignments", body);
            case "resultPolicy" -> config.put("resultPolicy", body);
            case "review" -> config.put("review", body);
            default -> throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "未知向导步骤: " + step, 422);
        }

        exam.setWizardConfig(JsonHelper.toJson(config));
        examRepository.save(exam);
    }

    public record PublishRequest(String previewToken, boolean reuseConfirmed, String reuseReason) {}
    private record Publication(List<Map<String, Object>> lines, ExamRoster roster, Map<String, Object> preview,
                               List<ExamMakeupService.Reused> reused, String reason, String token) {}

    @Transactional
    public Map<String, Object> preflight(String id, PublishRequest request) {
        SecurityUtils.requireAdmin();
        Exam exam = lockExam(id);
        Publication prepared = prepare(exam, JsonHelper.toMap(exam.getWizardConfig()), request);
        exam.setPreviewToken(Boolean.TRUE.equals(prepared.preview.get("ready")) ? prepared.token : null);
        return prepared.preview;
    }

    private Publication prepare(Exam exam, Map<String, Object> config, PublishRequest request) {
        if (!"draft".equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅草稿状态可发布", 422);
        }
        var rules = section(config, "rules");
        var ruleLines = resolveRuleLines(rules);
        var settings = section(config, "assignments");
        ExamRoster roster = resolveAssignees(settings);
        List<Map<String, Object>> issues = new ArrayList<>();
        if (exam.getMakeupOf() != null && (!"selected".equals(settings.get("mode"))
                || !stringList(settings.get("departmentIds")).isEmpty())) {
            issues.add(issue("EXM_INVALID_ASSIGNMENTS", "补考须从原考试未达标名单中选择员工"));
        }
        if (!roster.invalid().isEmpty()) {
            issues.add(issue("EXM_INVALID_ASSIGNMENTS", "请移除无效或已停用的人员和部门"));
        }
        String reason = request != null && request.reuseReason() != null ? request.reuseReason().strip() : "";
        boolean confirmed = request != null && request.reuseConfirmed();
        if (confirmed && (reason.isBlank() || reason.length() > 500)) {
            issues.add(issue("EXM_REUSE_REASON", "确认复用已公开题目须提供 1 至 500 字的理由"));
        }
        var reused = makeup.check(exam, roster.members().stream().map(ExamRoster.Member::employeeId).toList(),
                ruleLines, confirmed && !reason.isBlank(), issues);
        var preview = validatePublication(exam, config, ruleLines, roster.members().size(), issues);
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

    private Map<String, Object> validatePublication(Exam exam, Map<String, Object> config,
            List<Map<String, Object>> ruleLines, int assigneeCount, List<Map<String, Object>> issues) {
        if (exam.getTitle() == null || exam.getTitle().isBlank() || "未命名考试".equals(exam.getTitle())) {
            issues.add(issue("EXM_MISSING_TITLE", "缺少考试标题"));
        }
        if (exam.getOpenStartAt() == null || exam.getStopAttemptAt() == null
                || !exam.getStopAttemptAt().isAfter(exam.getOpenStartAt())
                || !exam.getStopAttemptAt().isAfter(Instant.now())) {
            issues.add(issue("EXM_MISSING_OPEN_WINDOW", "停止新开卷时间必须晚于开放开始时间和当前时间"));
        }
        if (lifecycleSupport.hasPlatformOutage()) {
            issues.add(issue("ATT_EXAM_PAUSED", "平台故障处理中，请恢复后重新预检"));
        }
        Map<String, Object> policy = section(config, "resultPolicy");
        if (!List.of("afterSubmit", "afterExamEnd").contains(String.valueOf(policy.getOrDefault("revealTiming", "afterSubmit")))) {
            issues.add(issue("EXM_INVALID_VISIBILITY", "请检查成绩公开时间"));
        }
        Map<String, Object> rules = section(config, "rules");
        int duration = intValue(rules.get("durationMinutes"), 0);
        int attempts = intValue(rules.get("maxAttempts"), 0);
        if (duration < 1 || duration > 480 || attempts < 1 || attempts > 10) {
            issues.add(issue("EXM_INVALID_LIMITS", "时长须为 1 至 480 分钟，次数须为 1 至 10 次"));
        }
        if (ruleLines.isEmpty() || ruleLines.size() > 50) {
            issues.add(issue("EXM_MISSING_RULES", "请配置 1 至 50 条组卷规则"));
        }

        if (ruleLines.stream().map(line -> line.get("bankId")).distinct().count() > 10) {
            issues.add(issue("EXM_TOO_MANY_BANKS", "单场考试最多引用 10 个题库"));
        }
        int totalQuestions = 0;
        BigDecimal totalScore = BigDecimal.ZERO;
        Map<String, Integer> owners = new HashMap<>();
        for (int i = 0; i < ruleLines.size(); i++) {
            Map<String, Object> line = ruleLines.get(i);
            if (!Objects.toString(line.get("knowledgePointId"), "").isBlank()
                    && Objects.toString(line.get("categoryId"), "").isBlank()) {
                issues.add(issue("EXM_MISSING_CATEGORY", "指定知识点时须同时选择分类", i));
            }
            int count = intValue(line.get("drawCount"), 0);
            BigDecimal score = decimalValue(line.get("scorePerQuestion"), BigDecimal.ZERO);
            if (count < 1 || count > 100 || score.signum() <= 0 || score.stripTrailingZeros().scale() > 2) {
                issues.add(issue("EXM_INVALID_DRAW_COUNT", "请检查抽题数量和单题分值（正数，最多两位小数）", i));
                continue;
            }
            totalQuestions += count;
            totalScore = totalScore.add(score.multiply(BigDecimal.valueOf(count)));
            List<String> pool = stringList(line.get("candidateVersionIds"));
            if (pool.size() < count) {
                Map<String, Object> shortage = issue("EXM_INSUFFICIENT_POOL", "规则行 " + (i + 1) + " 题池不足", i);
                shortage.put("required", count);
                shortage.put("available", pool.size());
                shortage.put("shortage", count - pool.size());
                issues.add(shortage);
            }
            Set<Integer> overlaps = new LinkedHashSet<>();
            for (String version : pool) {
                Integer previous = owners.putIfAbsent(version, i);
                if (previous != null) overlaps.add(previous);
            }
            for (int previous : overlaps) {
                Map<String, Object> overlap = issue("EXM_OVERLAPPING_RULES",
                        "规则行 " + (previous + 1) + " 与 " + (i + 1) + " 候选题集重叠", previous);
                overlap.put("otherLineIndex", i);
                issues.add(overlap);
            }
        }
        if (owners.size() > 50000) {
            issues.add(issue("EXM_POOL_TOO_LARGE", "单场候选题不能超过 50000 道"));
        }
        if (totalQuestions > 100) {
            issues.add(issue("EXM_PAPER_TOO_LARGE", "单场试卷不得超过 100 题"));
        }
        BigDecimal passingScore = ExamScores.passingScore(rules);
        if (exam.getMakeupOf() != null) makeup.validateScores(exam.getMakeupOf(), totalScore, passingScore, issues);
        if (passingScore == null || passingScore.signum() < 0 || passingScore.compareTo(totalScore) > 0) {
            issues.add(issue("EXM_INVALID_PASSING_SCORE", "及格分必须在 0 和试卷总分之间"));
        }

        if (assigneeCount == 0 || assigneeCount > MAX_ASSIGNEES) {
            issues.add(issue("EXM_INVALID_ASSIGNMENTS", "应考人数须为 1 至 2000 名在职员工"));
        }
        boolean ready = issues.isEmpty();
        Map<String, Object> result = new HashMap<>();
        result.put("examId", exam.getId());
        result.put("ready", ready);
        result.put("passed", ready);
        result.put("issues", issues);
        result.put("totalQuestions", totalQuestions);
        result.put("totalScore", totalScore);
        result.put("assigneeCount", assigneeCount);
        return result;
    }

    @Transactional
    public void publishExam(String id, PublishRequest request) {
        SecurityUtils.requireAdmin();
        Exam exam = lockExam(id);
        // Use the same lock as department moves and employee updates until the roster is frozen.
        departmentRepository.lockOrganization();
        Map<String, Object> config = JsonHelper.toMap(exam.getWizardConfig());
        Map<String, Object> rules = section(config, "rules");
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
        int durationMinutes = intValue(rules.get("durationMinutes"), 60);
        int maxAttempts = intValue(rules.get("maxAttempts"), 1);
        BigDecimal passingScore = decimalValue(rules.get("passingScore"), BigDecimal.ZERO);

        int versionNo = publishedVersionRepository.findTopByExamIdOrderByVersionNoDesc(id)
                .map(v -> v.getVersionNo() + 1).orElse(1);

        Map<String, Object> publishConfig = new LinkedHashMap<>();
        publishConfig.put("title", exam.getTitle());
        publishConfig.put("description", exam.getDescription());
        publishConfig.put("openStartAt", exam.getOpenStartAt().toString());
        publishConfig.put("stopAttemptAt", exam.getStopAttemptAt().toString());
        publishConfig.put("durationMinutes", durationMinutes);
        publishConfig.put("maxAttempts", maxAttempts);
        publishConfig.put("passingScore", passingScore);
        if (config.containsKey("resultPolicy")) {
            publishConfig.put("resultPolicy", config.get("resultPolicy"));
        }

        ExamPublishedVersion version = new ExamPublishedVersion();
        version.setId(IdGenerator.newId("epv"));
        version.setExamId(id);
        version.setVersionNo(versionNo);
        version.setConfigJson(JsonHelper.toJson(publishConfig));
        version.setPublishedAt(Instant.now());
        publishedVersionRepository.save(version);

        List<ExamRuleLine> ruleLineEntities = new ArrayList<>(ruleLines.size());
        int lineOrder = 1;
        for (Map<String, Object> line : ruleLines) {
            ExamRuleLine ruleLine = new ExamRuleLine();
            ruleLine.setId(IdGenerator.newId("erl"));
            ruleLine.setPublishedVersionId(version.getId());
            ruleLine.setLineOrder(lineOrder++);
            ruleLine.setFilterJson(JsonHelper.toJson(line));
            ruleLine.setDrawCount(intValue(line.get("drawCount"), 1));
            ruleLine.setScorePerQuestion(decimalValue(line.get("scorePerQuestion"), BigDecimal.ONE));
            ruleLineEntities.add(ruleLine);
        }
        ruleLineRepository.saveAll(ruleLineEntities);

        saveAssignmentBatch(version.getId(), assignees);
        auditService.log("exam.snapshot", "Exam", id, null, Map.of("publishedVersionId", version.getId(),
                "assignees", assignees.size(), "rules", ruleLines.size(),
                "candidates", ruleLines.stream().mapToInt(line -> stringList(line.get("candidateVersionIds")).size()).sum()), null);
        exam.setPublishedVersionId(version.getId());
        exam.setLifecycle("openForAttempt");
        if (exam.getExamCode() == null || exam.getExamCode().isBlank()) {
            exam.setExamCode(allocateExamCode());
        }
        examRepository.save(exam);
        auditService.log(
                "exam.publish",
                "Exam",
                id,
                Map.of("lifecycle", "draft"),
                Map.of("lifecycle", exam.getLifecycle(), "publishedVersionId", version.getId()),
                null
        );
    }

    @Transactional
    public void cancelExam(String id, String employeeVisibleReason, String internalReason) {
        SecurityUtils.requireAdmin();
        Exam exam = lockExam(id);
        if (employeeVisibleReason == null || employeeVisibleReason.isBlank()
                || internalReason == null || internalReason.isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "须分别填写员工可见说明和管理员内部原因", 422);
        }
        if ("cancelled".equals(exam.getLifecycle())) return;
        if (exam.getPublishedVersionId() == null) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "只能取消已发布的考试", 422);
        }
        String previousLifecycle = exam.getLifecycle();
        if (exam.getMakeupOf() != null) lockExam(exam.getMakeupOf());
        exam.setLifecycle("cancelled");
        attemptRepository.findLockedByExamIdAndAttentionFlagTrueOrderByIdAsc(id).forEach(attention::clear);
        exam.setEmployeeVisibleReason(employeeVisibleReason);
        examRepository.save(exam);
        auditService.log(
                "exam.cancel",
                "Exam",
                id,
                Map.of("lifecycle", previousLifecycle),
                Map.of(
                        "lifecycle", "cancelled",
                        "reviewPreviouslyDisclosed", attemptRepository.existsByExamIdAndReviewDisclosedAtIsNotNull(id),
                        "reason", internalReason,
                        "employeeVisibleReason", employeeVisibleReason
                ),
                internalReason
        );
    }

    public Map<String, Object> getMonitor(String id) {
        return examSummary(id, true);
    }

    public Map<String, Object> getScoreSummary(String id) {
        return examSummary(id, false);
    }

    private Map<String, Object> examSummary(String id, boolean monitor) {
        SecurityUtils.requireAdmin();
        Exam exam = getExam(id);
        Map<String, Object> dto = new LinkedHashMap<>();
        Instant now = Instant.now();
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);
        dto.put("examId", id);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("lifecycle", lifecycle);
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("endBlockReason", "closing".equals(lifecycle) ? lifecycleSupport.wrappingBlockReason(exam, now) : null);
        dto.put("closingRemainingSeconds", lifecycleSupport.closingRemainingSeconds(exam, now));
        dto.putAll(examScores.summary(exam, lifecycle));
        if (monitor) dto.put("attentionAttempts", attention.review(exam, now));
        return dto;
    }

    public Map<String, Object> getAdminAttemptView(String examId, String attemptId) {
        SecurityUtils.requireAdmin();
        ExamAttempt attempt = getAttempt(attemptId);
        if (!examId.equals(attempt.getExamId())) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404);
        }
        Map<String, Object> dto = new LinkedHashMap<>();
        Exam exam = getExam(examId);
        dto.put("lifecycle", lifecycleSupport.resolveLifecycle(exam));
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("employeeVisibleReason", attempt.getEmployeeVisibleReason());
        dto.put("internalReason", attempt.getVoidReason());
        dto.put("attentionFlag", attempt.isAttentionFlag());
        dto.put("attentionReason", attempt.getAttentionReason());
        dto.put("attemptId", attempt.getId());
        dto.put("examId", attempt.getExamId());
        dto.put("employeeId", attempt.getEmployeeId());
        dto.put("attemptNumber", attempt.getAttemptNumber());
        dto.put("attemptStatus", attempt.getAttemptStatus());
        dto.put("voided", attempt.isVoided());
        dto.put("startedAt", attempt.getStartedAt());
        dto.put("submittedAt", attempt.getSubmittedAt());
        ExamResult result = resultRepository.findByExamAttemptId(attemptId).orElse(null);
        if (result != null) {
            dto.put("totalScore", result.getTotalScore());
            dto.put("maxScore", result.getMaxScore());
            dto.put("passed", ExamScores.passed(result, examScores.passingScore(exam)));
        }
        Map<String, Object> paper = loadPaper(attemptId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) paper.getOrDefault("items", List.of());
        Map<String, List<String>> answersByItem = confirmedAnswersByItem(attemptId);
        for (Map<String, Object> item : items) {
            String itemId = String.valueOf(item.get("itemId"));
            item.put("employeeAnswer", answersByItem.getOrDefault(itemId, List.of()));
            Object versionId = item.get("questionVersionId");
            if (versionId != null) {
                QuestionVersion version = questionService.requireVersion(String.valueOf(versionId));
                item.put("standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()));
            }
        }
        dto.put("paper", paper);
        return dto;
    }

    public List<Map<String, Object>> listExamTasks() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        List<ExamAssignment> assignments = assignmentRepository.findByEmployeeId(employeeId);
        if (assignments.isEmpty()) {
            return List.of();
        }

        Set<String> versionIds = assignments.stream()
                .map(ExamAssignment::getPublishedVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> examIds = publishedVersionRepository.findAllById(versionIds).stream()
                .map(ExamPublishedVersion::getExamId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return examRepository.findAllById(examIds).stream()
                .map(exam -> employeeExamToDto(exam, employeeId))
                .toList();
    }

    public Map<String, Object> getExamTaskDetail(String id) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = requireAssignedEmployeeExam(id, employeeId);
        return employeeExamToDto(exam, employeeId);
    }

    public Map<String, Object> locateExamByCode(String examCode) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        if (examCode == null || examCode.isBlank()) {
            throw examNotFoundForEmployee();
        }
        Exam exam = examRepository.findByExamCode(examCode.trim().toUpperCase())
                .orElseThrow(this::examNotFoundForEmployee);
        requireAssignedEmployeeExam(exam.getId(), employeeId);
        return employeeExamToDto(exam, employeeId);
    }

    @Transactional(readOnly = true)
    public PageDto<Map<String, Object>> listExamRecords(int page, int pageSize) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码须大于零，每页限 1 至 100 条记录", 422);
        }
        Page<ExamAttempt> result = attemptRepository.findByEmployeeIdOrderByCreatedAtDesc(
                employeeId, PageRequest.of(page - 1, pageSize));
        Set<String> examIds = result.getContent().stream()
                .map(ExamAttempt::getExamId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Exam> exams = examRepository.findAllById(examIds).stream()
                .collect(Collectors.toMap(Exam::getId, exam -> exam));
        Set<String> versionIds = result.getContent().stream()
                .map(ExamAttempt::getPublishedVersionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, ExamPublishedVersion> versions = publishedVersionRepository.findAllById(versionIds).stream()
                .collect(Collectors.toMap(ExamPublishedVersion::getId, version -> version));
        Map<String, ExamScores.Employee> histories = new HashMap<>();
        Instant now = Instant.now();
        return new PageDto<>(result.getContent().stream()
                .map(attempt -> attemptSummaryToDto(
                        attempt,
                        exams.get(attempt.getExamId()),
                        versions.get(attempt.getPublishedVersionId()),
                        histories.computeIfAbsent(attempt.getExamId(), id -> examScores.employee(id, employeeId)),
                        now, false))
                .toList(),
                result.getTotalElements(), page, pageSize);
    }

    @Transactional
    public Map<String, Object> startAttempt(String examId, String key) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = getExam(examId);
        if (exam.getPublishedVersionId() == null || "cancelled".equals(exam.getLifecycle()) || exam.isResultLocked()) {
            throw BusinessException.of(ErrorCode.ATT_WINDOW_CLOSED, "当前不可开卷", 422);
        }
        // Serialize openings for one assignee without blocking other employees.
        assignmentRepository.findLockedByPublishedVersionIdAndEmployeeId(exam.getPublishedVersionId(), employeeId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.ATT_NOT_ASSIGNED, "不在应考名单", 403));

        String scope = "exam:start:" + examId + ":" + employeeId;
        String previous = idempotencyService.find(key, scope, String.class).orElse(null);
        if (previous != null) {
            ExamAttempt original = getAttempt(previous);
            if (!"inProgress".equals(original.getAttemptStatus()) && !"submitting".equals(original.getAttemptStatus())) {
                throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "本次作答已结束", 409);
            }
            return buildStartResponse(original);
        }
        ExamScores.Employee history = examScores.employee(examId, employeeId);
        if (history.activeAttempt() != null) {
            idempotencyService.store(key, scope, history.activeAttempt().getId());
            return buildStartResponse(history.activeAttempt());
        }

        Instant now = Instant.now();
        if ("paused".equals(exam.getRunStatus())) {
            throw BusinessException.of(ErrorCode.ATT_EXAM_PAUSED, "考试已暂停", 403);
        }
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);
        if ("notStarted".equals(lifecycle)) {
            throw BusinessException.of(ErrorCode.ATT_NOT_STARTED, "考试尚未开始", 422);
        }
        if (!"openForAttempt".equals(lifecycle)) {
            throw BusinessException.of(ErrorCode.ATT_WINDOW_CLOSED, "当前不可开卷", 422);
        }
        ExamPublishedVersion version = publishedVersionRepository.findById(exam.getPublishedVersionId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "发布版本不存在", 404));
        Map<String, Object> versionConfig = JsonHelper.toMap(version.getConfigJson());
        if (ExamScores.passingScore(versionConfig) == null) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布信息不完整，请联系管理员核对", 422);
        }
        if (remainingAttempts(history, versionConfig) == 0) {
            throw BusinessException.of(ErrorCode.ATT_NO_REMAINING_OPPORTUNITY, "本场已无后续参加机会", 422);
        }
        int attemptNumber = history.lastAttemptNumber() + 1;
        int durationMinutes = intValue(versionConfig.get("durationMinutes"), 60);

        ExamAttempt attempt = new ExamAttempt();
        attempt.setId(IdGenerator.newId("eat"));
        attempt.setExamId(examId);
        attempt.setEmployeeId(employeeId);
        attempt.setPublishedVersionId(version.getId());
        attempt.setAttemptNumber(attemptNumber);
        attempt.setVoided(false);
        attempt.setStartedAt(now);
        attempt.setExpiresAt(now.plus(Duration.ofMinutes(durationMinutes)));
        entityManager.persist(attempt);
        idempotencyService.store(key, scope, attempt.getId());
        var response = buildStartResponse(attempt, generatePaper(attempt));
        // Flush this paper before taking the shared audit lock, still in the same transaction.
        entityManager.flush();
        auditService.log("attempt.start", "ExamAttempt", attempt.getId(), null, Map.of("examId", examId,
                "number", attemptNumber, "versionId", version.getId()), null);
        return response;
    }

    public Map<String, Object> getActiveAttemptForExam(String examId) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = requireAssignedEmployeeExam(examId, employeeId);
        if ("cancelled".equals(exam.getLifecycle()) || exam.isResultLocked()) {
            return Collections.emptyMap();
        }
        List<String> activeStatuses = List.of("inProgress", "submitting");
        return attemptRepository.findByExamIdAndEmployeeIdAndAttemptStatusIn(examId, employeeId, activeStatuses)
                .map(this::buildStartResponse)
                .orElse(Collections.emptyMap());
    }

    public Map<String, Object> getAttemptDetail(String attemptId) {
        ExamAttempt attempt = getAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        Exam exam = getExam(attempt.getExamId());
        Instant now = Instant.now();
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);

        Map<String, Object> dto = new HashMap<>();
        dto.put("attemptId", attempt.getId());
        dto.put("examId", attempt.getExamId());
        dto.put("attemptStatus", attempt.getAttemptStatus());
        dto.put("attemptNumber", attempt.getAttemptNumber());
        dto.put("timing", buildTiming(attempt, now));
        dto.put("lifecycle", lifecycle);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("inObservation", lifecycleSupport.isAttemptInObservation(attempt, now));
        dto.put("observationRemainingSeconds", lifecycleSupport.observationRemainingSeconds(attempt.getExpiresAt(), now));
        if (canReadLivePaper(attempt, exam)) {
            dto.put("confirmedAnswers", listConfirmedAnswers(attemptId));
        }
        return dto;
    }

    public Map<String, Object> getPaper(String attemptId) {
        ExamAttempt attempt = getAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        if (!canReadLivePaper(attempt, getExam(attempt.getExamId()))) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "试卷已关闭，请通过成绩页查看复盘", 409);
        }
        return loadPaper(attemptId);
    }

    private boolean canReadLivePaper(ExamAttempt attempt, Exam exam) {
        return "inProgress".equals(attempt.getAttemptStatus()) && !attempt.isVoided()
                && !"cancelled".equals(exam.getLifecycle()) && !exam.isResultLocked();
    }

    private Map<String, Object> loadPaper(String attemptId) {
        return buildPaperFromItems(attemptId, paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attemptId));
    }

    private Map<String, Object> buildPaperFromItems(String attemptId, List<ExamPaperItem> items) {
        List<PaperHelper.PaperItemSource> sources = items.stream()
                .map(i -> new PaperHelper.PaperItemSource(i.getId(), i.getItemOrder(), i.getQuestionVersionId(), i.getScore()))
                .toList();
        return PaperHelper.buildPaper(attemptId, sources, questionService);
    }

    @Transactional
    public SaveAnswerResponse saveAnswer(String attemptId, String itemId, SaveAnswerRequest request) {
        ExamAttempt attempt = lockAttempt(attemptId);
        requireWritable(attempt);
        if (!paperItemRepository.existsByIdAndExamAttemptId(itemId, attemptId)) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "试题不存在", 404);
        }
        Instant now = Instant.now();
        if (lifecycleSupport.isAttemptInObservation(attempt, now)) {
            throw BusinessException.of(ErrorCode.ANS_IN_OBSERVATION, "答题时间已到，正在确认平台运行状态", 409);
        }
        if (lifecycleSupport.isAttemptExpired(attempt, now)) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "尝试已到期", 409);
        }

        ExamAnswer answer = answerRepository.findByExamAttemptIdAndPaperItemId(attemptId, itemId)
                .orElseGet(() -> {
                    ExamAnswer a = new ExamAnswer();
                    a.setId(IdGenerator.newId("eans"));
                    a.setExamAttemptId(attemptId);
                    a.setPaperItemId(itemId);
                    a.setAnswerVersion(0);
                    return a;
                });

        if (request.answerVersion() == answer.getAnswerVersion()
                && request.answer().equals(JsonHelper.toStringList(answer.getAnswerJson()))) {
            return new SaveAnswerResponse(itemId, answer.getAnswerVersion(), answer.getSaveStatus(), answer.getConfirmedAt());
        }
        if (request.answerVersion() <= answer.getAnswerVersion()) {
            throw BusinessException.of(ErrorCode.ANS_VERSION_CONFLICT, "答案版本冲突", 409);
        }

        answer.setAnswerJson(JsonHelper.toJson(request.answer()));
        answer.setAnswerVersion(request.answerVersion());
        answer.setSaveStatus("saved");
        answer.setConfirmedAt(Instant.now());
        // Existing answers are already managed by this transaction.
        entityManager.persist(answer);

        return new SaveAnswerResponse(itemId, answer.getAnswerVersion(), "saved", answer.getConfirmedAt());
    }

    @Transactional
    public void submitAttempt(String attemptId, String reason) {
        ExamAttempt attempt = lockAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        if ("completed".equals(attempt.getAttemptStatus())) {
            return;
        }
        requireWritable(attempt);
        Instant now = Instant.now();
        if (lifecycleSupport.isAttemptInObservation(attempt, now)) {
            throw BusinessException.of(ErrorCode.ANS_IN_OBSERVATION, "答题时间已到，正在确认平台运行状态", 409);
        }
        if (lifecycleSupport.isAttemptExpired(attempt, now)) {
            finishAttempt(attempt, "timeout");
            return;
        }
        if (!"manual".equals(reason)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅服务端可处理到期交卷", 422);
        }
        if (answerRepository.findByExamAttemptId(attemptId).stream().anyMatch(a -> !"saved".equals(a.getSaveStatus()))) {
            throw BusinessException.of(ErrorCode.ANS_UNCONFIRMED_ANSWERS, "存在未确认答案", 409);
        }
        finishAttempt(attempt, "manual");
    }

    public List<String> findExpiredAttemptIds() {
        Instant cutoff = Instant.now().minusSeconds(lifecycleSupport.windowSeconds());
        return attemptRepository.findExpiredIdsExcludingPausedExams("inProgress", cutoff);
    }

    @Transactional
    public void advanceExamLifecycles() {
        Instant now = Instant.now();
        for (Exam exam : examRepository.findByLifecycle("openForAttempt")) {
            if ("ended".equals(lifecycleSupport.resolveLifecycle(exam, now))) {
                exam.setLifecycle("ended");
                examRepository.save(exam);
            }
        }
    }

    /**
     * System-initiated timeout submission. Runs in its own transaction so that one failing attempt
     * cannot roll back a whole batch of simultaneous expiries, and skips the owner check because
     * there is no authenticated principal on the scheduler thread.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void autoSubmitAttempt(String attemptId) {
        ExamAttempt attempt = lockAttempt(attemptId);
        if (!"inProgress".equals(attempt.getAttemptStatus())) {
            return;
        }
        Exam exam = getExam(attempt.getExamId());
        Instant now = Instant.now();
        if (!canReadLivePaper(attempt, exam) || "paused".equals(exam.getRunStatus())) {
            return;
        }
        if (!lifecycleSupport.isAttemptPastObservation(attempt, now)) {
            return;
        }
        finishAttempt(attempt, "timeout");
    }

    private void finishAttempt(ExamAttempt attempt, String reason) {
        attempt.setAttemptStatus("completed");
        attempt.setSubmitReason(reason != null ? reason : "manual");
        attempt.setSubmittedAt(Instant.now());
        attemptRepository.save(attempt);
        try {
            scoreAttempt(attempt);
        } catch (RuntimeException failure) {
            attention.scoringFailed(attempt.getId());
            throw failure;
        }
        attention.clear(attempt);
        auditService.log("attempt.submit", "ExamAttempt", attempt.getId(), Map.of("status", "inProgress"),
                Map.of("status", "completed", "examId", attempt.getExamId()), attempt.getSubmitReason());
        auditService.log("attempt.score", "ExamAttempt", attempt.getId(), null,
                Map.of("examId", attempt.getExamId(), "versionId", attempt.getPublishedVersionId()), null);
    }

    @Transactional
    public Map<String, Object> getAttemptResult(String attemptId) {
        // Keep cancellation, outage locks and voiding ordered with first disclosure.
        Exam exam = examRepository.findForReview(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
        ExamAttempt attempt = lockAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        ExamScores.Employee history = examScores.employee(exam.getId(), attempt.getEmployeeId());
        ExamPublishedVersion version = publishedVersionRepository.findById(attempt.getPublishedVersionId()).orElse(null);
        Map<String, Object> dto = attemptSummaryToDto(attempt, exam, version, history, Instant.now(), true);
        switch (String.valueOf(dto.get("resultState"))) {
            case "locked" -> dto.put("neutralMessage", "结果锁定，异常处理中，请等待企业通知");
            case "closing" -> dto.put("neutralMessage", "考试正在收尾，正在确认平台运行状态");
            case "cancelled" -> dto.put("cancelNotice",
                    exam.getEmployeeVisibleReason() != null && !exam.getEmployeeVisibleReason().isBlank()
                            ? exam.getEmployeeVisibleReason() : "考试已取消");
        }
        return dto;
    }

    private void putVisibleScore(Map<String, Object> dto, ExamAttempt attempt, ExamScores.Employee history,
                                 Map<String, Object> visibility, BigDecimal passingScore) {
        ExamResult result = history.result(attempt);
        if (!ExamScores.valid(attempt, result) || !ExamResultVisibility.flag(visibility, "summaryVisible")) {
            return;
        }
        if (ExamResultVisibility.flag(visibility, "showScore")) {
            dto.put("totalScore", result.getTotalScore());
            dto.put("maxScore", result.getMaxScore());
            if (history.officialAttempt() != null) {
                dto.put("isOfficialAttempt", attempt.getId().equals(history.officialAttempt().getId()));
            }
        }
        if (passingScore != null && ExamResultVisibility.flag(visibility, "passConclusionVisible")) {
            dto.put("passed", result.getTotalScore().compareTo(passingScore) >= 0);
        }
        if (passingScore != null && ExamResultVisibility.flag(visibility, "passingScoreVisible")) {
            dto.put("passingScore", passingScore);
        }
    }

    private void putResultDetails(Map<String, Object> dto, ExamResult result,
                                  Map<String, Object> visibility, boolean includeItems) {
        if (result == null || !ExamResultVisibility.flag(visibility, "summaryVisible")) return;
        boolean review = includeItems && ExamResultVisibility.flag(visibility, "perItemReviewAllowed");
        if (!review && !ExamResultVisibility.flag(visibility, "showCorrectCount")
                && !ExamResultVisibility.flag(visibility, "showWrongCount")) return;
        Map<String, ExamPaperItem> paperById = new HashMap<>();
        Map<String, QuestionVersion> versions = Map.of();
        if (review) {
            List<ExamPaperItem> paper = paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(result.getExamAttemptId());
            versions = questionService.requireVersions(
                    paper.stream().map(ExamPaperItem::getQuestionVersionId).collect(Collectors.toSet()));
            for (ExamPaperItem item : paper) paperById.put(item.getId(), item);
        }
        Object parsed = JsonHelper.parse(result.getDetailJson());
        int correct = 0;
        int wrong = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        if (parsed instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    if (Boolean.TRUE.equals(map.get("isCorrect"))) {
                        correct++;
                    } else if (map.get("userAnswer") instanceof List<?> answers && !answers.isEmpty()) {
                        wrong++;
                    }
                    if (review) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        copy.put("itemId", map.get("itemId"));
                        var paperItem = paperById.get(map.get("itemId"));
                        var question = paperItem == null ? null : versions.get(paperItem.getQuestionVersionId());
                        if (question != null) {
                            copy.put("stem", question.getStem());
                            copy.put("type", question.getType());
                        }
                        if (ExamResultVisibility.flag(visibility, "showAnswers")) {
                            if (question != null) {
                                copy.put("options", JsonHelper.toMapList(question.getOptionsJson()));
                                copy.put("score", paperItem.getScore());
                            }
                            if (ExamResultVisibility.flag(visibility, "showScore") && map.get("score") != null) {
                                copy.put("earnedScore", map.get("score"));
                            }
                            copy.put("userAnswer", map.get("userAnswer"));
                            copy.put("standardAnswer", map.get("standardAnswer"));
                            copy.put("isCorrect", map.get("isCorrect"));
                        }
                        if (ExamResultVisibility.flag(visibility, "showExplanation")) {
                            copy.put("explanation", map.get("explanation"));
                        }
                        items.add(copy);
                    }
                }
            }
        }
        if (ExamResultVisibility.flag(visibility, "showCorrectCount")) {
            dto.put("correctCount", correct);
        }
        if (ExamResultVisibility.flag(visibility, "showWrongCount")) {
            dto.put("wrongCount", wrong);
        }
        if (review) {
            dto.put("items", items);
        }
    }

    public ExamAttempt getAttempt(String attemptId) {
        return attemptRepository.findById(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
    }

    private record DrawRule(List<String> pool, int count, boolean all, BigDecimal score) {}

    private List<DrawRule> loadDrawRules(String publishedVersionId) {
        List<ExamRuleLine> ruleLines = ruleLineRepository
                .findByPublishedVersionIdOrderByLineOrderAsc(publishedVersionId);
        if (ruleLines.isEmpty()) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布版本缺少组卷规则", 422);
        }

        return ruleLines.stream().map(ruleLine -> {
            Map<String, Object> filter = JsonHelper.toMap(ruleLine.getFilterJson());
            List<String> pool = stringList(filter.get("candidateVersionIds"));
            boolean useEntireBank = "all".equals(filter.get("selection"));
            int drawCount = ruleLine.getDrawCount();
            if (drawCount <= 0 || pool.size() < drawCount || (useEntireBank && pool.size() != drawCount)) {
                throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布题池不完整，请联系管理员核对", 422);
            }
            return new DrawRule(pool, drawCount, useEntireBank, ruleLine.getScorePerQuestion());
        }).toList();
    }

    private List<ExamPaperItem> generatePaper(ExamAttempt attempt) {
        List<ExamPaperItem> paperItems = new ArrayList<>();
        int order = 1;
        for (DrawRule rule : publishedRules.get(attempt.getPublishedVersionId())) {
            List<String> drawn = rule.all() ? rule.pool() : shuffledDraw(rule.pool(), rule.count());
            for (String versionId : drawn) {
                ExamPaperItem item = new ExamPaperItem();
                item.setId(IdGenerator.newId("epi"));
                item.setExamAttemptId(attempt.getId());
                item.setItemOrder(order++);
                item.setQuestionVersionId(versionId);
                item.setScore(rule.score());
                paperItems.add(item);
            }
        }
        // Merging assigned IDs would look up every new paper item before inserting it.
        paperItems.forEach(entityManager::persist);
        return paperItems;
    }

    private List<String> shuffledDraw(List<String> pool, int drawCount) {
        List<String> shuffled = new ArrayList<>(pool);
        // Only the drawn prefix needs a uniform shuffle without replacement.
        for (int i = 0; i < drawCount; i++) {
            Collections.swap(shuffled, i, ThreadLocalRandom.current().nextInt(i, shuffled.size()));
        }
        return shuffled.subList(0, drawCount);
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
            lines = mapList(rules.get("ruleLines"));
        }
        if (lines.size() > 50) return List.of();
        for (Map<String, Object> line : lines) {
            String bankId = stringValue(line.get("bankId"));
            List<String> pool = bankId == null || bankId.isBlank() ? List.of() :
                    questionService.findCandidateVersionIds(bankId, stringValue(line.get("type")),
                            stringValue(line.get("categoryId")), stringValue(line.get("knowledgePointId")),
                            stringValue(line.get("difficulty")));
            // Freeze exactly the IDs validated for this publication, never a client-provided pool.
            line.put("candidateVersionIds", pool);
            if (fixed) line.put("drawCount", pool.size());
            else line.remove("selection");
        }
        return lines;
    }

    private boolean hasSnapshot(String versionId) {
        List<ExamRuleLine> lines = ruleLineRepository.findByPublishedVersionIdOrderByLineOrderAsc(versionId);
        return !lines.isEmpty() && lines.stream().allMatch(line -> {
            Map<String, Object> filter = JsonHelper.toMap(line.getFilterJson());
            int count = stringList(filter.get("candidateVersionIds")).size();
            return line.getDrawCount() > 0 && count >= line.getDrawCount()
                    && (!"all".equals(filter.get("selection")) || count == line.getDrawCount());
        });
    }

    private void applyBasicWizardData(Exam exam, Map<String, Object> body) {
        if (body.containsKey("title")) {
            exam.setTitle(Objects.toString(body.get("title"), "未命名考试"));
        }
        if (body.containsKey("description")) {
            exam.setDescription(body.get("description") != null ? String.valueOf(body.get("description")) : null);
        }
        if (body.containsKey("openStartAt")) {
            exam.setOpenStartAt(parseInstant(body.get("openStartAt")));
        }
        if (body.containsKey("stopAttemptAt")) {
            exam.setStopAttemptAt(parseInstant(body.get("stopAttemptAt")));
        }
    }

    private ExamRoster resolveAssignees(Map<String, Object> settings) {
        String mode = stringValue(settings.get("mode"));
        boolean all = "allActive".equals(mode);
        if (!all && !"selected".equals(mode) && !"byDepartment".equals(mode)) {
            return new ExamRoster(List.of(), Set.of(), Set.of());
        }
        return ExamRoster.expand(departmentRepository.findAll(), employeeRepository.findByStatusOrderByEmployeeNoAsc("active"),
                all, stringList(settings.get("employeeIds")), stringList(settings.get("employeeNos")),
                stringList(settings.get("departmentIds")));
    }

    private void saveAssignmentBatch(String publishedVersionId, List<ExamRoster.Member> employees) {
        for (var member : employees) {
            ExamAssignment assignment = new ExamAssignment();
            assignment.setId(IdGenerator.newId("asg"));
            assignment.setPublishedVersionId(publishedVersionId);
            assignment.setEmployeeId(member.employeeId());
            assignment.setEmployeeNoSnapshot(member.employeeNo());
            assignment.setDisplayNameSnapshot(member.displayName());
            assignment.setDepartmentPathSnapshot(member.departmentPath());
            entityManager.persist(assignment);
        }
        assignmentRepository.flush();
    }

    private String normalizeWizardStep(String step) {
        return switch (step) {
            case "basic" -> "basic";
            case "rules" -> "rules";
            case "assignments", "assignees" -> "assignments";
            case "resultPolicy", "visibility" -> "resultPolicy";
            case "review" -> "review";
            default -> step;
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (value instanceof Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                result.add(new LinkedHashMap<>((Map<String, Object>) map));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Objects::nonNull).map(Object::toString).toList();
    }

    private Map<String, Object> issue(String code, String message) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("code", code);
        issue.put("message", message);
        return issue;
    }

    private Map<String, Object> issue(String code, String message, int ruleLineIndex) {
        Map<String, Object> issue = issue(code, message);
        issue.put("ruleLineIndex", ruleLineIndex);
        return issue;
    }

    private Instant parseInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        String text = String.valueOf(value);
        if (text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (java.time.format.DateTimeParseException ex) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "时间格式无效", 422);
        }
    }

    private int intValue(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return new BigDecimal(value.toString()).intValueExact();
        } catch (NumberFormatException | ArithmeticException ex) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "数量或时长必须是整数", 422);
        }
    }

    private BigDecimal decimalValue(Object value, BigDecimal defaultValue) {
        try {
            return value == null ? defaultValue : new BigDecimal(value.toString());
        } catch (NumberFormatException ex) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "分值格式无效", 422);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private void scoreAttempt(ExamAttempt attempt) {
        List<ExamPaperItem> items = paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attempt.getId());
        if (!attention.completePaper(attempt, items.size())) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "试卷明细不完整，暂时无法评分", 409);
        }
        // Scoring runs for every expiring attempt at once (PERF-03), so both the versions and the
        // answers are fetched in one query each rather than per paper item.
        Map<String, QuestionVersion> versions = questionService.requireVersions(items.stream()
                .map(ExamPaperItem::getQuestionVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, ExamAnswer> answersByItem = answerRepository.findByExamAttemptId(attempt.getId()).stream()
                .filter(answer -> "saved".equals(answer.getSaveStatus()))
                .collect(Collectors.toMap(ExamAnswer::getPaperItemId, answer -> answer));

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        List<Map<String, Object>> details = new ArrayList<>();

        for (ExamPaperItem item : items) {
            max = max.add(item.getScore());
            QuestionVersion version = versions.get(item.getQuestionVersionId());
            ExamAnswer answer = answersByItem.get(item.getId());
            List<String> userAnswer = answer == null ? List.of() : JsonHelper.toStringList(answer.getAnswerJson());
            boolean correct = !userAnswer.isEmpty() && scoringService.isCorrect(version, userAnswer);
            if (correct) {
                total = total.add(item.getScore());
            }
            details.add(Map.of(
                    "itemId", item.getId(),
                    "isCorrect", correct,
                    "score", correct ? item.getScore() : BigDecimal.ZERO,
                    "questionVersionId", version.getId(),
                    "answerVersion", answer == null ? 0 : answer.getAnswerVersion(),
                    "userAnswer", userAnswer,
                    "standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()),
                    "explanation", version.getExplanation() != null ? version.getExplanation() : ""
            ));
        }

        ExamResult result = resultRepository.findByExamAttemptId(attempt.getId()).orElseGet(ExamResult::new);
        if (result.getId() == null) {
            result.setId(IdGenerator.newId("ers"));
            result.setExamAttemptId(attempt.getId());
        }
        result.setTotalScore(total);
        result.setPassed(ExamScores.passed(result, examScores.passingScore(getExam(attempt.getExamId()))));
        result.setMaxScore(max);
        result.setDetailJson(JsonHelper.toJson(details));
        result.setOfficialValid(!attempt.isVoided());
        resultRepository.save(result);
    }

    private Map<String, List<String>> confirmedAnswersByItem(String attemptId) {
        return answerRepository.findByExamAttemptId(attemptId).stream()
                .filter(answer -> "saved".equals(answer.getSaveStatus()))
                .collect(Collectors.toMap(ExamAnswer::getPaperItemId, answer -> JsonHelper.toStringList(answer.getAnswerJson())));
    }

    private List<Map<String, Object>> listConfirmedAnswers(String attemptId) {
        return answerRepository.findByExamAttemptId(attemptId).stream()
                .filter(a -> "saved".equals(a.getSaveStatus()))
                .map(a -> {
                    Map<String, Object> dto = new HashMap<>();
                    dto.put("itemId", a.getPaperItemId());
                    dto.put("answer", JsonHelper.toStringList(a.getAnswerJson()));
                    dto.put("confirmedVersion", a.getAnswerVersion());
                    dto.put("saveStatus", a.getSaveStatus());
                    return dto;
                }).toList();
    }

    private ExamAttempt lockAttempt(String id) {
        return attemptRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
    }

    private void requireWritable(ExamAttempt attempt) {
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        Exam exam = getExam(attempt.getExamId());
        if (!canReadLivePaper(attempt, exam)) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "尝试已结束", 409);
        }
        if ("paused".equals(exam.getRunStatus())) {
            throw BusinessException.of(ErrorCode.ATT_EXAM_PAUSED, "考试已暂停", 403);
        }
    }

    private Map<String, Object> buildStartResponse(ExamAttempt attempt) {
        return buildStartResponse(attempt, paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attempt.getId()));
    }

    private Map<String, Object> buildStartResponse(ExamAttempt attempt, List<ExamPaperItem> items) {
        Map<String, Object> response = new HashMap<>();
        response.put("attemptId", attempt.getId());
        response.put("attemptNumber", attempt.getAttemptNumber());
        response.put("attemptStatus", attempt.getAttemptStatus());
        response.put("runStatus", getExam(attempt.getExamId()).getRunStatus());
        if ("inProgress".equals(attempt.getAttemptStatus())) {
            response.put("paper", buildPaperFromItems(attempt.getId(), items));
        }
        response.put("timing", buildTiming(attempt, Instant.now()));
        return response;
    }

    private Map<String, Object> buildTiming(ExamAttempt attempt, Instant now) {
        Map<String, Object> timing = new HashMap<>();
        timing.put("startedAt", attempt.getStartedAt());
        timing.put("expiresAt", attempt.getExpiresAt());
        timing.put("remainingSeconds", lifecycleSupport.remainingSeconds(attempt.getExpiresAt(), now));
        timing.put("observationRemainingSeconds", lifecycleSupport.observationRemainingSeconds(attempt.getExpiresAt(), now));
        timing.put("serverNow", now);
        return timing;
    }

    private Exam getExam(String id) {
        return examRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    private Map<String, Object> examToDto(Exam exam) {
        Instant now = Instant.now();
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", exam.getId());
        dto.put("title", exam.getTitle());
        dto.put("description", exam.getDescription());
        dto.put("lifecycle", lifecycle);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("openStartAt", exam.getOpenStartAt());
        dto.put("stopAttemptAt", exam.getStopAttemptAt());
        dto.put("publishedVersionId", exam.getPublishedVersionId());
        dto.put("examCode", exam.getExamCode());
        dto.put("portalUrl", exam.getId() != null ? portalBaseUrl + "/exams/" + exam.getId() : null);
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("resultState", lifecycleSupport.resultState(exam, now));
        dto.put("endBlockReason", "closing".equals(lifecycle) ? lifecycleSupport.wrappingBlockReason(exam, now) : null);
        dto.put("closingRemainingSeconds", lifecycleSupport.closingRemainingSeconds(exam, now));
        attachRuleSummary(dto, exam);
        if ("cancelled".equals(lifecycle)) {
            dto.put("employeeVisibleReason", exam.getEmployeeVisibleReason());
        }
        return dto;
    }

    private Map<String, Object> employeeExamToDto(Exam exam, String employeeId) {
        Map<String, Object> dto = examToDto(exam);
        ExamScores.Employee history = examScores.employee(exam.getId(), employeeId);
        var published = publishedVersionRepository.findById(exam.getPublishedVersionId());
        Map<String, Object> config = published.map(version -> JsonHelper.toMap(version.getConfigJson())).orElse(Map.of());
        putEligibility(dto, exam, history, config);
        ExamAttempt latest = history.latestAttempt();
        if (latest != null) {
            dto.put("latestAttemptId", latest.getId());
            dto.put("attemptStatus", latest.getAttemptStatus());
            if (latest.isVoided() && !"cancelled".equals(exam.getLifecycle())) {
                dto.put("employeeVisibleReason", latest.getEmployeeVisibleReason());
            }
        }
        String lifecycle = String.valueOf(dto.get("lifecycle"));
        boolean available = published.isPresent() && history.officialAttempt() != null
                && exam.getPublishedVersionId().equals(history.officialAttempt().getPublishedVersionId())
                && canRevealResult(dto, exam, history);
        var flags = ExamResultVisibility.flags(section(config, "resultPolicy"), available, lifecycle);
        dto.put("reviewAvailable", List.of("showScore", "showCorrectCount", "showWrongCount", "perItemReviewAllowed")
                .stream().anyMatch(flag -> ExamResultVisibility.flag(flags, flag))
                || (ExamResultVisibility.flag(flags, "passConclusionVisible") && ExamScores.passingScore(config) != null));
        return dto;
    }

    private boolean canRevealResult(Map<String, Object> dto, Exam exam, ExamScores.Employee history) {
        return "available".equals(dto.get("resultState")) && "normal".equals(exam.getRunStatus())
                && (!"ended".equals(dto.get("lifecycle")) || (exam.getStopAttemptAt() != null && history.activeAttempt() == null));
    }

    private int remainingAttempts(ExamScores.Employee history, Map<String, Object> config) {
        BigDecimal threshold = ExamScores.passingScore(config);
        if (threshold == null || Boolean.TRUE.equals(history.passed(threshold))) return 0;
        return Math.max(0, intValue(config.get("maxAttempts"), 1) - history.usedAttempts());
    }

    private void putEligibility(Map<String, Object> dto, Exam exam, ExamScores.Employee history,
                                Map<String, Object> config) {
        String participation = history.participationStatus(String.valueOf(dto.get("lifecycle")));
        dto.put("participationStatus", participation);
        dto.put("participationLabel", participation);
        dto.put("isMakeup", exam.getMakeupOf() != null);
        int remaining = remainingAttempts(history, config);
        dto.put("usedAttempts", history.usedAttempts());
        dto.put("remainingAttempts", remaining);
        if (history.activeAttempt() != null && !"cancelled".equals(exam.getLifecycle()) && !exam.isResultLocked()) {
            dto.put("activeAttemptId", history.activeAttempt().getId());
        }
        dto.put("canStartNewAttempt", remaining > 0 && history.activeAttempt() == null
                && "openForAttempt".equals(dto.get("lifecycle")) && "normal".equals(exam.getRunStatus())
                && !exam.isResultLocked() && hasSnapshot(exam.getPublishedVersionId()));
    }

    private void attachRuleSummary(Map<String, Object> dto, Exam exam) {
        if (exam.getPublishedVersionId() == null) {
            return;
        }
        publishedVersionRepository.findById(exam.getPublishedVersionId()).ifPresent(version -> {
            Map<String, Object> config = JsonHelper.toMap(version.getConfigJson());
            int durationMinutes = intValue(config.get("durationMinutes"), 60);
            int maxAttempts = intValue(config.get("maxAttempts"), 1);
            dto.put("durationMinutes", durationMinutes);
            dto.put("maxAttempts", maxAttempts);
            Map<String, Object> ruleSummary = new LinkedHashMap<>();
            ruleSummary.put("durationMinutes", durationMinutes);
            ruleSummary.put("maxAttempts", maxAttempts);
            ruleSummary.put("stopAttemptAt", exam.getStopAttemptAt());
            dto.put("ruleSummary", ruleSummary);
        });
    }

    private Exam requireAssignedEmployeeExam(String examId, String employeeId) {
        Exam exam = examRepository.findById(examId).orElseThrow(this::examNotFoundForEmployee);
        if (exam.getPublishedVersionId() == null) {
            throw examNotFoundForEmployee();
        }
        assignmentRepository.findByPublishedVersionIdAndEmployeeId(exam.getPublishedVersionId(), employeeId)
                .orElseThrow(this::examNotFoundForEmployee);
        return exam;
    }

    private BusinessException examNotFoundForEmployee() {
        return BusinessException.of(ErrorCode.NOT_FOUND, EMPLOYEE_EXAM_NOT_FOUND, 404);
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

    private Map<String, Object> attemptFacts(ExamAttempt attempt, String lifecycle) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("attemptId", attempt.getId());
        dto.put("examId", attempt.getExamId());
        dto.put("attemptStatus", attempt.getAttemptStatus());
        dto.put("attemptNumber", attempt.getAttemptNumber());
        dto.put("startedAt", attempt.getStartedAt());
        dto.put("submittedAt", attempt.getSubmittedAt());
        dto.put("submitted", attempt.getSubmittedAt() != null);
        dto.put("voided", attempt.isVoided());
        if (attempt.isVoided() && !"cancelled".equals(lifecycle)) {
            dto.put("employeeVisibleReason", attempt.getEmployeeVisibleReason());
        }
        return dto;
    }

    private Map<String, Object> attemptSummaryToDto(
            ExamAttempt attempt,
            Exam exam,
            ExamPublishedVersion version,
            ExamScores.Employee history,
            Instant now,
            boolean includeItems
    ) {
        String lifecycle = exam == null ? null : lifecycleSupport.resolveLifecycle(exam, now);
        Map<String, Object> dto = attemptFacts(attempt, lifecycle);
        if (exam != null) {
            String resultState = lifecycleSupport.resultState(exam, now);
            dto.put("examTitle", exam.getTitle());
            dto.put("examCode", exam.getExamCode());
            dto.put("lifecycle", lifecycle);
            dto.put("runStatus", exam.getRunStatus());
            dto.put("resultLocked", exam.isResultLocked());
            dto.put("resultState", resultState);
            if ("cancelled".equals(lifecycle)) {
                dto.put("employeeVisibleReason", exam.getEmployeeVisibleReason());
            }
            Map<String, Object> versionConfig = version != null ? JsonHelper.toMap(version.getConfigJson()) : Map.of();
            putEligibility(dto, exam, history, versionConfig);
            ExamResult result = history.result(attempt);
            boolean available = version != null && version.getId().equals(exam.getPublishedVersionId())
                    && canRevealResult(dto, exam, history);
            var policy = section(versionConfig, "resultPolicy");
            var passingScore = ExamScores.passingScore(versionConfig);
            var examVisibility = ExamResultVisibility.flags(policy, available, lifecycle);
            var visibility = ExamScores.valid(attempt, result) ? examVisibility
                    : ExamResultVisibility.flags(policy, false, lifecycle);
            dto.put("visibility", visibility);
            putVisibleScore(dto, attempt, history, visibility, passingScore);
            putResultDetails(dto, result, visibility, includeItems);
            if (includeItems) {
                // Only the selected attempt may disclose a paper or create a disclosure audit.
                dto.put("attempts", history.attempts().stream().map(other -> {
                    var row = attemptFacts(other, lifecycle);
                    if (Objects.equals(other.getPublishedVersionId(), exam.getPublishedVersionId())) {
                        putVisibleScore(row, other, history, examVisibility, passingScore);
                    }
                    return row;
                }).toList());
            }
            if (dto.get("items") instanceof List<?> items && !items.isEmpty() && attempt.getReviewDisclosedAt() == null
                    && attempt.getEmployeeId().equals(SecurityUtils.getCurrentEmployeeId())
                    && attemptRepository.markReviewDisclosed(attempt.getId(), now) == 1) {
                auditService.log("attempt.review.disclose", "ExamAttempt", attempt.getId(), null,
                        Map.of("examId", exam.getId(), "disclosedSolutions", visibility.get("showAnswers"),
                                "explanation", visibility.get("showExplanation")), null);
            }
        }
        return dto;
    }
}
