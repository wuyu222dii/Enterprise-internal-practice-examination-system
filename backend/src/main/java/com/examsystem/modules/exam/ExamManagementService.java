package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamDescriptionRevision;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamDescriptionRevisionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class ExamManagementService {

    private final ExamAttentionService attention;
    private final ExamScores examScores;
    private final ExamRepository examRepository;
    private final ExamAttemptRepository attemptRepository;
    private final AuditService auditService;
    private final ExamDescriptionRevisionRepository descriptionRevisionRepository;
    private final ExamAccess access;
    private final ExamView examView;

    public ExamManagementService(
            ExamAttentionService attention,
            ExamScores examScores,
            ExamRepository examRepository,
            ExamAttemptRepository attemptRepository,
            AuditService auditService,
            ExamDescriptionRevisionRepository descriptionRevisionRepository,
            ExamAccess access,
            ExamView examView
    ) {
        this.attention = attention;
        this.examScores = examScores;
        this.examRepository = examRepository;
        this.attemptRepository = attemptRepository;
        this.auditService = auditService;
        this.descriptionRevisionRepository = descriptionRevisionRepository;
        this.access = access;
        this.examView = examView;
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
        exam.setDescription(ExamConfig.stringValue(body.get("description")));
        exam.setResultLocked(false);
        exam.setWizardConfig("{}");
        exam.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        examRepository.save(exam);
        auditService.log("exam.create", "Exam", exam.getId(), null, Map.of("lifecycle", Exam.DRAFT), null);
        return examView.examToDto(exam);
    }

    public Map<String, Object> getAdminExam(String id) {
        SecurityUtils.requireAdmin();
        Exam exam = access.getExam(id);
        Map<String, Object> dto = adminExamToDto(exam);
        if (Exam.DRAFT.equals(exam.getLifecycle())) {
            dto.put("wizardConfig", JsonHelper.toMap(exam.getWizardConfig()));
        }
        return dto;
    }

    private Map<String, Object> adminExamToDto(Exam exam) {
        Map<String, Object> dto = examView.examToDto(exam);
        if (exam.getMakeupOf() != null) dto.put("makeupOf", exam.getMakeupOf());
        if (exam.getPublishedVersionId() != null) {
            boolean missingPool = !examView.hasSnapshot(exam.getPublishedVersionId());
            boolean missingScore = examScores.passingScore(exam) == null;
            dto.put("reviewRequired", missingPool || missingScore);
            if (missingPool || missingScore) {
                dto.put("reviewReason", (missingPool ? "缺少发布时题池快照。" : "")
                        + (missingScore ? "缺少有效及格分。" : "") + "请核对发布记录，新开卷已暂停。");
            }
        }
        return dto;
    }

    @Transactional
    public void patchExam(String id, Map<String, Object> body) {
        SecurityUtils.requireAdmin();
        Exam exam = access.lockExam(id);
        boolean published = exam.getPublishedVersionId() != null && !Exam.DRAFT.equals(exam.getLifecycle());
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
        access.getExam(id);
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
        Exam exam = access.lockExam(id);
        if (!Exam.DRAFT.equals(exam.getLifecycle())) {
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

    @Transactional
    public void cancelExam(String id, String employeeVisibleReason, String internalReason) {
        SecurityUtils.requireAdmin();
        Exam exam = access.lockExam(id);
        if (employeeVisibleReason == null || employeeVisibleReason.isBlank()
                || internalReason == null || internalReason.isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "须分别填写员工可见说明和管理员内部原因", 422);
        }
        if (Exam.CANCELLED.equals(exam.getLifecycle())) return;
        if (exam.getPublishedVersionId() == null) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "只能取消已发布的考试", 422);
        }
        String previousLifecycle = exam.getLifecycle();
        if (exam.getMakeupOf() != null) access.lockExam(exam.getMakeupOf());
        exam.setLifecycle(Exam.CANCELLED);
        attemptRepository.findLockedByExamIdAndAttentionFlagTrueOrderByIdAsc(id).forEach(attention::clear);
        exam.setEmployeeVisibleReason(employeeVisibleReason);
        examRepository.save(exam);
        auditService.log(
                "exam.cancel",
                "Exam",
                id,
                Map.of("lifecycle", previousLifecycle),
                Map.of(
                        "lifecycle", Exam.CANCELLED,
                        "reviewPreviouslyDisclosed", attemptRepository.existsByExamIdAndReviewDisclosedAtIsNotNull(id),
                        "reason", internalReason,
                        "employeeVisibleReason", employeeVisibleReason
                ),
                internalReason
        );
    }

    private void applyBasicWizardData(Exam exam, Map<String, Object> body) {
        if (body.containsKey("title")) {
            exam.setTitle(Objects.toString(body.get("title"), "未命名考试"));
        }
        if (body.containsKey("description")) {
            exam.setDescription(body.get("description") != null ? String.valueOf(body.get("description")) : null);
        }
        if (body.containsKey("openStartAt")) {
            exam.setOpenStartAt(ExamConfig.parseInstant(body.get("openStartAt")));
        }
        if (body.containsKey("stopAttemptAt")) {
            exam.setStopAttemptAt(ExamConfig.parseInstant(body.get("stopAttemptAt")));
        }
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
}
