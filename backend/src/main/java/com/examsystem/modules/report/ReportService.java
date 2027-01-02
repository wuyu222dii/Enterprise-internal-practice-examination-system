package com.examsystem.modules.report;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.PageDto;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.ExamLifecycleSupport;
import com.examsystem.modules.exam.ExamScores;
import com.examsystem.modules.exam.ExamMonitorService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import com.examsystem.modules.report.dto.AttemptSummary;
import com.examsystem.modules.report.dto.EmployeeScore;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
public class ReportService {

    private final ExamAttemptRepository attemptRepository;
    private final ExamResultRepository resultRepository;
    private final ExamMonitorService monitor;
    private final ExamRepository examRepository;
    private final ExamScores scores;
    private final ExamLifecycleSupport lifecycleSupport;
    private final AuditService auditService;

    public ReportService(
            ExamAttemptRepository attemptRepository,
            ExamResultRepository resultRepository,
            ExamMonitorService monitor,
            ExamRepository examRepository,
            ExamScores scores,
            ExamLifecycleSupport lifecycleSupport,
            AuditService auditService
    ) {
        this.attemptRepository = attemptRepository;
        this.resultRepository = resultRepository;
        this.monitor = monitor;
        this.examRepository = examRepository;
        this.scores = scores;
        this.lifecycleSupport = lifecycleSupport;
        this.auditService = auditService;
    }

    public Map<String, Object> getScoreSummary(String examId) {
        SecurityUtils.requireAdmin();
        return monitor.getScoreSummary(examId);
    }

    public PageDto<EmployeeScore> listEmployeeScores(String examId, int page, int pageSize) {
        SecurityUtils.requireAdmin();
        Exam exam = exam(examId);
        String lifecycle = lifecycleSupport.resolveLifecycle(exam);
        BigDecimal threshold = scores.passingScore(exam);
        Page<ExamScores.Row> result = scores.page(exam, pageRequest(page, pageSize));
        boolean official = !exam.isResultLocked() && !"cancelled".equals(lifecycle);
        List<EmployeeScore> items = result.stream().map(row -> scoreRow(row, lifecycle, threshold, official)).toList();
        return new PageDto<>(items, result.getTotalElements(), page, pageSize);
    }

    public PageDto<AttemptSummary> listAttempts(String examId, String employeeId, int page, int pageSize) {
        SecurityUtils.requireAdmin();
        BigDecimal threshold = scores.passingScore(exam(examId));
        PageRequest request = pageRequest(page, pageSize);
        Page<ExamAttempt> result = employeeId == null
                ? attemptRepository.findByExamIdOrderByEmployeeIdAscAttemptNumberAsc(examId, request)
                : attemptRepository.findByExamIdAndEmployeeIdOrderByAttemptNumberAsc(examId, employeeId, request);
        Map<String, ExamResult> results = scores.loadResults(result.getContent());
        List<AttemptSummary> items = result.stream()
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
        return monitor.getAdminAttemptView(examId, attemptId);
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
        if (exam.getMakeupOf() != null) {
            examRepository.findLockedById(exam.getMakeupOf()).orElseThrow();
        }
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

    private EmployeeScore scoreRow(ExamScores.Row score, String lifecycle, BigDecimal threshold, boolean official) {
        ExamAssignment assignment = score.assignment();
        ExamScores.Employee person = score.employee();
        ExamAttempt attempt = official ? person.officialAttempt() : null;
        ExamResult result = official ? person.officialResult() : null;
        return new EmployeeScore(
                assignment.getEmployeeId(), assignment.getEmployeeNoSnapshot(),
                assignment.getDisplayNameSnapshot(), assignment.getDepartmentPathSnapshot(),
                person.participationStatus(lifecycle), person.totalAttempts(), official ? person.validAttempts() : 0,
                result == null ? null : result.getTotalScore(), result == null ? null : result.getMaxScore(),
                ExamScores.passed(result, threshold), ExamScores.effectiveSeconds(attempt),
                attempt == null ? null : attempt.getId(), attempt == null ? null : attempt.getAttemptNumber());
    }

    private AttemptSummary attemptRow(ExamAttempt attempt, ExamResult result, BigDecimal threshold) {
        return new AttemptSummary(
                attempt.getId(), attempt.getEmployeeId(), attempt.getAttemptNumber(), attempt.getAttemptStatus(),
                attempt.isVoided(), attempt.isAttentionFlag(), attempt.getAttentionReason(), attempt.getStartedAt(),
                attempt.getSubmittedAt(), attempt.getEmployeeVisibleReason(), attempt.getVoidReason(),
                result == null ? null : result.getTotalScore(), result == null ? null : result.getMaxScore(),
                ExamScores.passed(result, threshold));
    }
}
