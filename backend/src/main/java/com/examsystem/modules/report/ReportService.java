package com.examsystem.modules.report;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.PageDto;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.ExamLifecycleSupport;
import com.examsystem.modules.exam.ExamScores;
import com.examsystem.modules.exam.ExamService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import com.examsystem.modules.report.entity.ExportJob;
import com.examsystem.modules.report.repository.ExportJobRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class ReportService {

    private final ExamAttemptRepository attemptRepository;
    private final ExamResultRepository resultRepository;
    private final ExportJobRepository exportJobRepository;
    private final ExamService examService;
    private final ExamRepository examRepository;
    private final ExamScores scores;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExportJobRunner exportJobRunner;
    private final FileStore fileStore;
    private final AuditService auditService;

    public ReportService(
            ExamAttemptRepository attemptRepository,
            ExamResultRepository resultRepository,
            ExportJobRepository exportJobRepository,
            ExamService examService,
            ExamRepository examRepository,
            ExamScores scores,
            ExamLifecycleSupport lifecycleSupport,
            ExportJobRunner exportJobRunner,
            FileStore fileStore,
            AuditService auditService
    ) {
        this.attemptRepository = attemptRepository;
        this.resultRepository = resultRepository;
        this.exportJobRepository = exportJobRepository;
        this.examService = examService;
        this.examRepository = examRepository;
        this.scores = scores;
        this.lifecycleSupport = lifecycleSupport;
        this.exportJobRunner = exportJobRunner;
        this.fileStore = fileStore;
        this.auditService = auditService;
    }

    public Map<String, Object> getScoreSummary(String examId) {
        SecurityUtils.requireAdmin();
        return examService.getScoreSummary(examId);
    }

    public PageDto<Map<String, Object>> listEmployeeScores(String examId, int page, int pageSize) {
        SecurityUtils.requireAdmin();
        Exam exam = exam(examId);
        String lifecycle = lifecycleSupport.resolveLifecycle(exam);
        BigDecimal threshold = scores.passingScore(exam);
        Page<ExamScores.Row> result = scores.page(exam, pageRequest(page, pageSize));
        List<Map<String, Object>> items = result.stream().map(row -> scoreRow(row, lifecycle, threshold,
                !exam.isResultLocked() && !"cancelled".equals(lifecycle))).toList();
        return new PageDto<>(items, result.getTotalElements(), page, pageSize);
    }

    public PageDto<Map<String, Object>> listAttempts(String examId, String employeeId, int page, int pageSize) {
        SecurityUtils.requireAdmin();
        BigDecimal threshold = scores.passingScore(exam(examId));
        PageRequest request = pageRequest(page, pageSize);
        Page<ExamAttempt> result = employeeId == null
                ? attemptRepository.findByExamIdOrderByEmployeeIdAscAttemptNumberAsc(examId, request)
                : attemptRepository.findByExamIdAndEmployeeIdOrderByAttemptNumberAsc(examId, employeeId, request);
        Map<String, ExamResult> results = scores.loadResults(result.getContent());
        List<Map<String, Object>> items = result.stream()
                .map(attempt -> attemptRow(attempt, results.get(attempt.getId()), threshold)).toList();
        return new PageDto<>(items, result.getTotalElements(), page, pageSize);
    }

    private PageRequest pageRequest(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码须大于零，每页限 1 至 100 人或条记录", 422);
        }
        return PageRequest.of(page - 1, size);
    }

    private Exam exam(String examId) {
        return examRepository.findById(examId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    public Map<String, Object> getAttemptDetail(String examId, String attemptId) {
        return examService.getAdminAttemptView(examId, attemptId);
    }

    @Transactional
    public void voidAttempt(String examId, String attemptId, String employeeVisibleReason, String internalReason) {
        SecurityUtils.requireAdmin();
        if (employeeVisibleReason == null || employeeVisibleReason.isBlank()
                || internalReason == null || internalReason.isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "须分别填写员工可见说明和管理员内部原因", 422);
        }
        // Keep eligibility for linked rounds stable while a score is being voided.
        Exam exam = examRepository.findLockedById(examId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
        if (exam.getMakeupOf() != null) examRepository.findLockedById(exam.getMakeupOf()).orElseThrow();
        ExamAttempt attempt = attemptRepository.findLockedById(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
        if (!examId.equals(attempt.getExamId())) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404);
        }
        if (attempt.isVoided() || "voided".equals(attempt.getAttemptStatus())) {
            return;
        }
        if ("submitting".equals(attempt.getAttemptStatus())) {
            throw BusinessException.of(ErrorCode.SCR_SUBMIT_IN_PROGRESS, "交卷处理中，请等待评分完成后再作废", 409);
        }
        if (exam.isResultLocked() || "cancelled".equals(exam.getLifecycle())
                || !List.of("inProgress", "completed").contains(attempt.getAttemptStatus())) {
            throw BusinessException.of(ErrorCode.SCR_ATTEMPT_NOT_VOIDABLE, "当前状态不可作废", 409);
        }
        Map<String, Object> before = Map.of("attemptStatus", attempt.getAttemptStatus(), "voided", attempt.isVoided());
        var prior = scores.employee(examId, attempt.getEmployeeId()).officialAttempt();
        if (attempt.isAttentionFlag()) {
            attempt.setAttentionReason(null);
            auditService.log("attempt.attention.clear", "ExamAttempt", attemptId, null, Map.of("examId", examId), "管理员作废");
        }
        attempt.setVoided(true);
        attempt.setVoidReason(internalReason);
        attempt.setEmployeeVisibleReason(employeeVisibleReason);
        attempt.setAttemptStatus("voided");
        resultRepository.findByExamAttemptId(attemptId).ifPresent(result -> result.setOfficialValid(false));
        var current = scores.employee(examId, attempt.getEmployeeId()).officialAttempt();
        auditService.log("exam.score.recalculate", "Exam", examId,
                Map.of("officialAttemptId", prior == null ? "" : prior.getId()),
                Map.of("officialAttemptId", current == null ? "" : current.getId()), "attempt.void");
        auditService.log(
                "attempt.void",
                "ExamAttempt",
                attemptId,
                before,
                Map.of("attemptStatus", "voided", "voided", true, "employeeVisibleReason", employeeVisibleReason),
                internalReason
        );
    }

    @Transactional
    public Map<String, Object> createExport(String examId) {
        SecurityUtils.requireAdmin();
        requireExportable(exam(examId));
        ExportJob job = new ExportJob();
        job.setId(IdGenerator.newId("exp"));
        job.setExamId(examId);
        job.setStatus("pending");
        job.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        exportJobRepository.save(job);
        auditService.log("export.create", "ExportJob", job.getId(), null, Map.of("examId", examId), null);
        runExportAfterCommit(job.getId());

        Map<String, Object> dto = new HashMap<>();
        dto.put("jobId", job.getId());
        dto.put("status", job.getStatus());
        return dto;
    }

    public Map<String, Object> getExportJob(String jobId) {
        SecurityUtils.requireAdmin();
        ExportJob job = exportJobRepository.findById(jobId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导出任务不存在", 404));
        Map<String, Object> dto = new HashMap<>();
        dto.put("jobId", job.getId());
        dto.put("status", job.getStatus());
        dto.put("downloadUrl", "/admin/exports/" + job.getId() + "/download");
        dto.put("expiresAt", job.getExpiresAt());
        return dto;
    }

    public Resource downloadExport(String jobId) {
        SecurityUtils.requireAdmin();
        ExportJob job = exportJobRepository.findById(jobId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导出任务不存在", 404));
        Exam exam = exam(job.getExamId());
        requireExportable(exam);
        if (job.getExpiresAt() != null && !job.getExpiresAt().isAfter(Instant.now())) {
            throw BusinessException.of(ErrorCode.REP_EXPORT_EXPIRED, "导出文件已过期，请重新导出", 410);
        }
        if (!"completed".equals(job.getStatus()) || job.getFileKey() == null) {
            throw BusinessException.of(ErrorCode.REP_EXPORT_NOT_READY, "导出尚未完成", 422);
        }
        if ("cancelled".equals(exam.getLifecycle()) && !job.getFileKey().endsWith("-history.xlsx")) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "考试已取消，请重新导出历史记录", 409);
        }
        Resource resource = fileStore.read(job.getFileKey())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导出文件不存在", 404));
        auditService.log("export.download", "ExportJob", jobId, null, Map.of("examId", job.getExamId()), null);
        return resource;
    }

    private void requireExportable(Exam exam) {
        if (exam.isResultLocked() && !"cancelled".equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "成绩已锁定，暂停导出", 409);
        }
    }

    /**
     * The async worker reads the job by id, so it must not start before the enclosing transaction
     * has made that row visible.
     */
    private void runExportAfterCommit(String jobId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            exportJobRunner.runExport(jobId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                exportJobRunner.runExport(jobId);
            }
        });
    }

    private Map<String, Object> scoreRow(ExamScores.Row score, String lifecycle, BigDecimal threshold, boolean official) {
        ExamAssignment assignment = score.assignment();
        ExamScores.Employee person = score.employee();
        ExamAttempt attempt = official ? person.officialAttempt() : null;
        ExamResult result = official ? person.officialResult() : null;
        Map<String, Object> row = new HashMap<>();
        row.put("employeeId", assignment.getEmployeeId());
        row.put("employeeNo", assignment.getEmployeeNoSnapshot());
        row.put("displayName", assignment.getDisplayNameSnapshot());
        row.put("departmentPath", assignment.getDepartmentPathSnapshot());
        row.put("participationStatus", person.participationStatus(lifecycle));
        row.put("totalAttempts", person.totalAttempts());
        row.put("validAttempts", official ? person.validAttempts() : 0);
        row.put("totalScore", result == null ? null : result.getTotalScore());
        row.put("maxScore", result == null ? null : result.getMaxScore());
        row.put("passed", ExamScores.passed(result, threshold));
        row.put("effectiveSeconds", ExamScores.effectiveSeconds(attempt));
        row.put("officialAttemptId", attempt == null ? null : attempt.getId());
        row.put("officialAttemptNumber", attempt == null ? null : attempt.getAttemptNumber());
        return row;
    }

    private Map<String, Object> attemptRow(ExamAttempt attempt, ExamResult result, BigDecimal threshold) {
        Map<String, Object> row = new HashMap<>();
        row.put("attemptId", attempt.getId());
        row.put("employeeId", attempt.getEmployeeId());
        row.put("attemptNumber", attempt.getAttemptNumber());
        row.put("attemptStatus", attempt.getAttemptStatus());
        row.put("voided", attempt.isVoided());
        row.put("attentionFlag", attempt.isAttentionFlag());
        row.put("attentionReason", attempt.getAttentionReason());
        row.put("startedAt", attempt.getStartedAt());
        row.put("submittedAt", attempt.getSubmittedAt());
        row.put("employeeVisibleReason", attempt.getEmployeeVisibleReason());
        row.put("internalReason", attempt.getVoidReason());
        row.put("totalScore", result == null ? null : result.getTotalScore());
        row.put("maxScore", result == null ? null : result.getMaxScore());
        row.put("passed", ExamScores.passed(result, threshold));
        return row;
    }
}
