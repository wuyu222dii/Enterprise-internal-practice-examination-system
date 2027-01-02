package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class ExamMonitorService {

    private final ExamAttentionService attention;
    private final ExamScores examScores;
    private final ExamResultRepository resultRepository;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamPaperService papers;
    private final ExamAccess access;

    public ExamMonitorService(
            ExamAttentionService attention,
            ExamScores examScores,
            ExamResultRepository resultRepository,
            ExamLifecycleSupport lifecycleSupport,
            ExamPaperService papers,
            ExamAccess access
    ) {
        this.attention = attention;
        this.examScores = examScores;
        this.resultRepository = resultRepository;
        this.lifecycleSupport = lifecycleSupport;
        this.papers = papers;
        this.access = access;
    }

    public Map<String, Object> getMonitor(String id) {
        return examSummary(id, true);
    }

    public Map<String, Object> getScoreSummary(String id) {
        return examSummary(id, false);
    }

    private Map<String, Object> examSummary(String id, boolean monitor) {
        SecurityUtils.requireAdmin();
        Exam exam = access.getExam(id);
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
        ExamAttempt attempt = access.getAttempt(attemptId);
        if (!examId.equals(attempt.getExamId())) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404);
        }
        Map<String, Object> dto = new LinkedHashMap<>();
        Exam exam = access.getExam(examId);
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
        dto.put("paper", papers.loadAdminPaper(attemptId));
        return dto;
    }
}
