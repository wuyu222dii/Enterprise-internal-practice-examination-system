package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Service
public class ExamOpeningService {

    private final EntityManager entityManager;
    private final ExamScores examScores;
    private final IdempotencyService idempotencyService;
    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamAssignmentRepository assignmentRepository;
    private final AuditService auditService;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamPaperService papers;
    private final ExamAccess access;

    public ExamOpeningService(
            EntityManager entityManager,
            ExamScores examScores,
            IdempotencyService idempotencyService,
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamAssignmentRepository assignmentRepository,
            AuditService auditService,
            ExamLifecycleSupport lifecycleSupport,
            ExamPaperService papers,
            ExamAccess access
    ) {
        this.entityManager = entityManager;
        this.examScores = examScores;
        this.idempotencyService = idempotencyService;
        this.publishedVersionRepository = publishedVersionRepository;
        this.assignmentRepository = assignmentRepository;
        this.auditService = auditService;
        this.lifecycleSupport = lifecycleSupport;
        this.papers = papers;
        this.access = access;
    }

    @Transactional
    public Map<String, Object> startAttempt(String examId, String key) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = access.getExam(examId);
        if (exam.getPublishedVersionId() == null || Exam.CANCELLED.equals(exam.getLifecycle()) || exam.isResultLocked()) {
            throw BusinessException.of(ErrorCode.ATT_WINDOW_CLOSED, "当前不可开卷", 422);
        }
        // Serialize openings for one assignee without blocking other employees.
        assignmentRepository.findLockedByPublishedVersionIdAndEmployeeId(exam.getPublishedVersionId(), employeeId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.ATT_NOT_ASSIGNED, "不在应考名单", 403));

        String scope = "exam:start:" + examId + ":" + employeeId;
        String previous = idempotencyService.find(key, scope, String.class).orElse(null);
        if (previous != null) {
            ExamAttempt original = access.getAttempt(previous);
            if (!ExamAttempt.IN_PROGRESS.equals(original.getAttemptStatus()) && !ExamAttempt.SUBMITTING.equals(original.getAttemptStatus())) {
                throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "本次作答已结束", 409);
            }
            return papers.buildStartResponse(original);
        }
        ExamScores.Employee history = examScores.employee(examId, employeeId);
        if (history.activeAttempt() != null) {
            idempotencyService.store(key, scope, history.activeAttempt().getId());
            return papers.buildStartResponse(history.activeAttempt());
        }

        Instant now = Instant.now();
        int durationMinutes = requireOpeningDuration(exam, history, now);
        int attemptNumber = history.lastAttemptNumber() + 1;

        ExamAttempt attempt = new ExamAttempt();
        attempt.setId(IdGenerator.newId("eat"));
        attempt.setExamId(examId);
        attempt.setEmployeeId(employeeId);
        attempt.setPublishedVersionId(exam.getPublishedVersionId());
        attempt.setAttemptNumber(attemptNumber);
        attempt.setVoided(false);
        attempt.setStartedAt(now);
        attempt.setExpiresAt(now.plus(Duration.ofMinutes(durationMinutes)));
        entityManager.persist(attempt);
        idempotencyService.store(key, scope, attempt.getId());
        var response = papers.buildStartResponse(attempt, papers.generatePaper(attempt));
        // Flush this paper before taking the shared audit lock, still in the same transaction.
        entityManager.flush();
        auditService.log("attempt.start", "ExamAttempt", attempt.getId(), null, Map.of("examId", examId,
                "number", attemptNumber, "versionId", exam.getPublishedVersionId()), null);
        return response;
    }

    private int requireOpeningDuration(Exam exam, ExamScores.Employee history, Instant now) {
        if (Exam.PAUSED.equals(exam.getRunStatus())) {
            throw BusinessException.of(ErrorCode.ATT_EXAM_PAUSED, "考试已暂停", 403);
        }
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);
        if ("notStarted".equals(lifecycle)) {
            throw BusinessException.of(ErrorCode.ATT_NOT_STARTED, "考试尚未开始", 422);
        }
        if (!Exam.OPEN_FOR_ATTEMPT.equals(lifecycle)) {
            throw BusinessException.of(ErrorCode.ATT_WINDOW_CLOSED, "当前不可开卷", 422);
        }
        ExamPublishedVersion version = publishedVersionRepository.findById(exam.getPublishedVersionId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "发布版本不存在", 404));
        Map<String, Object> versionConfig = JsonHelper.toMap(version.getConfigJson());
        if (ExamScores.passingScore(versionConfig) == null) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布信息不完整，请联系管理员核对", 422);
        }
        if (history.remainingAttempts(versionConfig) == 0) {
            throw BusinessException.of(ErrorCode.ATT_NO_REMAINING_OPPORTUNITY, "本场已无后续参加机会", 422);
        }
        return ExamConfig.intValue(versionConfig.get("durationMinutes"), 60);
    }
}
