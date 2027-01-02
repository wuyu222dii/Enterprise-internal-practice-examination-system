package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.dto.SaveAnswerRequest;
import com.examsystem.modules.exam.dto.SaveAnswerResponse;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAnswer;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.repository.ExamAnswerRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class ExamAttemptService {

    private final EntityManager entityManager;
    private final ExamAttentionService attention;
    private final IdempotencyService idempotencyService;
    private final ExamRepository examRepository;
    private final ExamAttemptRepository attemptRepository;
    private final ExamPaperItemRepository paperItemRepository;
    private final ExamAnswerRepository answerRepository;
    private final AuditService auditService;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamPaperService papers;
    private final ExamGradingService grading;
    private final ExamAccess access;

    public ExamAttemptService(
            EntityManager entityManager,
            ExamAttentionService attention,
            IdempotencyService idempotencyService,
            ExamRepository examRepository,
            ExamAttemptRepository attemptRepository,
            ExamPaperItemRepository paperItemRepository,
            ExamAnswerRepository answerRepository,
            AuditService auditService,
            ExamLifecycleSupport lifecycleSupport,
            ExamPaperService papers,
            ExamGradingService grading,
            ExamAccess access
    ) {
        this.entityManager = entityManager;
        this.attention = attention;
        this.idempotencyService = idempotencyService;
        this.examRepository = examRepository;
        this.attemptRepository = attemptRepository;
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.auditService = auditService;
        this.lifecycleSupport = lifecycleSupport;
        this.papers = papers;
        this.grading = grading;
        this.access = access;
    }

    @Transactional
    public SaveAnswerResponse saveAnswer(String attemptId, String itemId, SaveAnswerRequest request) {
        ExamAttempt attempt = access.lockAttempt(attemptId);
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
        answer.setSaveStatus(ExamAnswer.SAVED);
        answer.setConfirmedAt(Instant.now());
        // Existing answers are already managed by this transaction.
        entityManager.persist(answer);

        return new SaveAnswerResponse(itemId, answer.getAnswerVersion(), ExamAnswer.SAVED, answer.getConfirmedAt());
    }

    @Transactional
    public void submitOnce(String attemptId, String key, String reason) {
        String scope = "exam:submit:" + attemptId + ":" + SecurityUtils.getCurrentEmployeeId();
        idempotencyService.execute(key, scope, Object.class, () -> {
            submitAttempt(attemptId, reason);
            return Map.of();
        });
    }

    private void submitAttempt(String attemptId, String reason) {
        ExamAttempt attempt = access.lockAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        if (ExamAttempt.COMPLETED.equals(attempt.getAttemptStatus())) {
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
        if (answerRepository.findByExamAttemptId(attemptId).stream().anyMatch(a -> !ExamAnswer.SAVED.equals(a.getSaveStatus()))) {
            throw BusinessException.of(ErrorCode.ANS_UNCONFIRMED_ANSWERS, "存在未确认答案", 409);
        }
        finishAttempt(attempt, "manual");
    }

    public List<String> findExpiredAttemptIds() {
        Instant cutoff = Instant.now().minusSeconds(lifecycleSupport.windowSeconds());
        return attemptRepository.findExpiredIdsExcludingPausedExams(ExamAttempt.IN_PROGRESS, cutoff);
    }

    @Transactional
    public void advanceExamLifecycles() {
        Instant now = Instant.now();
        for (Exam exam : examRepository.findByLifecycle(Exam.OPEN_FOR_ATTEMPT)) {
            if (Exam.ENDED.equals(lifecycleSupport.resolveLifecycle(exam, now))) {
                exam.setLifecycle(Exam.ENDED);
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
        ExamAttempt attempt = access.lockAttempt(attemptId);
        if (!ExamAttempt.IN_PROGRESS.equals(attempt.getAttemptStatus())) {
            return;
        }
        Exam exam = access.getExam(attempt.getExamId());
        Instant now = Instant.now();
        if (!papers.canReadLivePaper(attempt, exam) || Exam.PAUSED.equals(exam.getRunStatus())) {
            return;
        }
        if (!lifecycleSupport.isAttemptPastObservation(attempt, now)) {
            return;
        }
        finishAttempt(attempt, "timeout");
    }

    private void finishAttempt(ExamAttempt attempt, String reason) {
        attempt.setAttemptStatus(ExamAttempt.COMPLETED);
        attempt.setSubmitReason(reason != null ? reason : "manual");
        attempt.setSubmittedAt(Instant.now());
        attemptRepository.save(attempt);
        try {
            grading.scoreAttempt(attempt);
        } catch (RuntimeException failure) {
            attention.scoringFailed(attempt.getId());
            throw failure;
        }
        attention.clear(attempt);
        auditService.log("attempt.submit", "ExamAttempt", attempt.getId(), Map.of("status", ExamAttempt.IN_PROGRESS),
                Map.of("status", ExamAttempt.COMPLETED, "examId", attempt.getExamId()), attempt.getSubmitReason());
        auditService.log("attempt.score", "ExamAttempt", attempt.getId(), null,
                Map.of("examId", attempt.getExamId(), "versionId", attempt.getPublishedVersionId()), null);
    }

    private void requireWritable(ExamAttempt attempt) {
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        Exam exam = access.getExam(attempt.getExamId());
        if (!papers.canReadLivePaper(attempt, exam)) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "尝试已结束", 409);
        }
        if (Exam.PAUSED.equals(exam.getRunStatus())) {
            throw BusinessException.of(ErrorCode.ATT_EXAM_PAUSED, "考试已暂停", 403);
        }
    }
}
