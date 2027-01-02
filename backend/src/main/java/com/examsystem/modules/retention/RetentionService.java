package com.examsystem.modules.retention;

import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.importjob.entity.ImportTask;
import com.examsystem.modules.importjob.repository.ImportTaskRepository;
import com.examsystem.modules.retention.repository.HistoryRetentionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);
    private static final int EXAM_AND_AUDIT_YEARS = 5;
    private static final int STUDY_YEARS = 2;

    private final ImportTaskRepository importTaskRepository;
    private final AuditService auditService;
    private final HistoryRetentionRepository history;
    private final FileRetentionService files;
    private final int importConfirmDays;
    private final int examRecordDays;
    private final int practiceRecordDays;
    private final int auditRecordDays;

    public RetentionService(
            ImportTaskRepository importTaskRepository,
            AuditService auditService,
            HistoryRetentionRepository history,
            FileRetentionService files,
            @Value("${exam.retention.import-confirm-days:30}") int importConfirmDays,
            @Value("${exam.retention.exam-record-days:1825}") int examRecordDays,
            @Value("${exam.retention.practice-record-days:730}") int practiceRecordDays,
            @Value("${exam.retention.audit-record-days:1825}") int auditRecordDays
    ) {
        this.importTaskRepository = importTaskRepository;
        this.auditService = auditService;
        this.history = history;
        this.files = files;
        this.importConfirmDays = importConfirmDays;
        this.examRecordDays = Math.max(examRecordDays, 1825);
        this.practiceRecordDays = Math.max(practiceRecordDays, 730);
        this.auditRecordDays = auditRecordDays;
    }

    @Transactional
    public void purgeExpired() {
        Instant now = Instant.now();
        expireImportConfirmations(now);
        purgeExamRecords(cutoff(now, EXAM_AND_AUDIT_YEARS, examRecordDays));
        purgePracticeAndMockRecords(cutoff(now, STUDY_YEARS, practiceRecordDays));
        auditService.expireBefore(cutoff(now, EXAM_AND_AUDIT_YEARS, auditRecordDays));
        files.purgeExpired(now);
    }

    // A shorter configured interval must never override the calendar-year minimum, including leap years.
    private Instant cutoff(Instant now, int years, int days) {
        Instant anniversary = now.atZone(ZoneOffset.UTC).minusYears(years).toInstant();
        Instant configured = now.minus(days, ChronoUnit.DAYS);
        return anniversary.isBefore(configured) ? anniversary : configured;
    }

    private void expireImportConfirmations(Instant now) {
        Instant cutoff = now.minus(importConfirmDays, ChronoUnit.DAYS);
        List<ImportTask> stale = importTaskRepository.findByStatusInAndLastActivityAtBefore(
                List.of("preview_ready", "needs_revalidation"), cutoff);
        for (ImportTask task : stale) {
            String previous = task.getStatus();
            task.setStatus("expired");
            task.setConfirmToken(null);
            importTaskRepository.save(task);
            auditService.log(
                    "retention.import.expire",
                    "ImportTask",
                    task.getId(),
                    Map.of("status", previous),
                    Map.of("status", "expired"),
                    "IMP-09 超过 " + importConfirmDays + " 天未确认"
            );
        }
        if (!stale.isEmpty()) {
            log.info("Expired {} import tasks older than {} days", stale.size(), importConfirmDays);
        }
    }

    private void purgeExamRecords(Instant before) {
        var removed = history.deleteClosedExamHistory(before);
        if (removed.attempts() > 0) {
            auditService.log("retention.exam.records", "ExamAttempt", null, null,
                    Map.of("attempts", removed.attempts(), "answers", removed.answers(),
                            "results", removed.results(), "paperItems", removed.paperItems()),
                    "考试已结束或取消且超过保留期");
        }
    }

    private void purgePracticeAndMockRecords(Instant before) {
        var removed = history.deleteStudyHistory(before);
        if (removed.practiceSessions() > 0 || removed.mockAttempts() > 0 || removed.wrongBook() > 0) {
            auditService.log("retention.practice.records", "PracticeSession", null, null,
                    Map.of("practiceSessions", removed.practiceSessions(), "mockAttempts", removed.mockAttempts(),
                            "wrongBook", removed.wrongBook()),
                    "练习和模拟历史超过保留期");
        }
    }
}
