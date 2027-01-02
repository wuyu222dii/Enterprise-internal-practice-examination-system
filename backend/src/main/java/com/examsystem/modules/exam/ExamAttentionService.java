package com.examsystem.modules.exam;

import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.ConcurrentLruCache;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class ExamAttentionService {
    private static final String SCORING = "评分失败，等待重新交卷或自动重试";
    private static final String TIMEOUT = "交卷处理超过 60 秒";
    private final ExamAttemptRepository attempts;
    private final ExamAssignmentRepository assignments;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final ConcurrentLruCache<String, Integer> paperSizes;

    public ExamAttentionService(ExamAttemptRepository attempts, ExamAssignmentRepository assignments,
                                AuditService audit, ApplicationEventPublisher events, ExamRuleLineRepository rules) {
        this.attempts = attempts;
        this.assignments = assignments;
        this.audit = audit;
        this.events = events;
        this.paperSizes = new ConcurrentLruCache<>(64, rules::expectedItemCount);
    }

    boolean completePaper(ExamAttempt attempt, int actual) {
        // Older exams without a rule snapshot may still have a complete persisted paper.
        int expected = paperSizes.get(attempt.getPublishedVersionId());
        return actual > 0 && (expected <= 0 || actual == expected);
    }

    record Failed(String attemptId) {}

    void scoringFailed(String attemptId) {
        events.publishEvent(new Failed(attemptId));
    }

    // An invalid score must roll back completely. Record the alert only after that transaction releases its locks.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void afterFailure(Failed failure) {
        attempts.findLockedById(failure.attemptId()).filter(a -> !a.isVoided() && active(a))
                .ifPresent(a -> flag(a, SCORING));
    }

    private static boolean active(ExamAttempt a) {
        return ExamAttempt.IN_PROGRESS.equals(a.getAttemptStatus()) || ExamAttempt.SUBMITTING.equals(a.getAttemptStatus());
    }

    @Transactional
    public List<Map<String, Object>> review(Exam exam, Instant now) {
        if (Exam.CANCELLED.equals(exam.getLifecycle()) || exam.getPublishedVersionId() == null) return List.of();
        var cutoff = now.minusSeconds(60);
        var inconsistent = new HashSet<>(attempts.inconsistentIds(exam.getId(), paperSizes.get(exam.getPublishedVersionId())));
        var ids = new HashSet<>(attempts.attentionIds(exam.getId(), cutoff));
        ids.addAll(inconsistent);
        if (ids.isEmpty()) return List.of();
        var owners = assignments.findByPublishedVersionId(exam.getPublishedVersionId()).stream()
                .collect(Collectors.toMap(ExamAssignment::getEmployeeId, a -> a));
        var rows = new ArrayList<Map<String, Object>>();
        // Acquire attempt locks in stable order before taking the audit sequence lock.
        for (ExamAttempt a : attempts.findLockedByIdInOrderByIdAsc(ids)) {
            String id = a.getId();
            String reason = null;
            if (!a.isVoided() && !"terminated".equals(a.getAttemptStatus())) {
                if (inconsistent.contains(id)) reason = "试卷或成绩记录异常，请核查";
                else if (active(a)) {
                    Instant due = ExamAttempt.IN_PROGRESS.equals(a.getAttemptStatus()) ? a.getExpiresAt()
                            : a.getSubmittedAt() == null ? a.getUpdatedAt() : a.getSubmittedAt();
                    // Flagging a legacy submission with no submittedAt also updates updatedAt.
                    boolean stalled = ExamAttempt.SUBMITTING.equals(a.getAttemptStatus()) && a.getSubmittedAt() == null
                            && TIMEOUT.equals(a.getAttentionReason());
                    if (Exam.NORMAL.equals(exam.getRunStatus()) && (stalled || !due.isAfter(cutoff))) reason = TIMEOUT;
                    else if (SCORING.equals(a.getAttentionReason())) reason = SCORING;
                }
            }
            if (reason == null) {
                clear(a);
                continue;
            }
            flag(a, reason);
            var owner = owners.get(a.getEmployeeId());
            rows.add(Map.of("attemptId", a.getId(), "employeeId", a.getEmployeeId(),
                    "employeeNo", owner == null ? "—" : owner.getEmployeeNoSnapshot(),
                    "displayName", owner == null ? "—" : owner.getDisplayNameSnapshot(),
                    "attemptNumber", a.getAttemptNumber(), "attemptStatus", a.getAttemptStatus(), "reason", reason));
        }
        return rows;
    }

    void clear(ExamAttempt attempt) {
        if (attempt.isAttentionFlag()) flag(attempt, null);
    }

    private void flag(ExamAttempt attempt, String reason) {
        if (java.util.Objects.equals(reason, attempt.getAttentionReason()) && attempt.isAttentionFlag() == (reason != null)) return;
        attempt.setAttentionReason(reason);
        audit.log(reason == null ? "attempt.attention.clear" : "attempt.attention", "ExamAttempt", attempt.getId(),
                null, Map.of("examId", attempt.getExamId(), "attentionFlag", reason != null), reason);
    }
}
