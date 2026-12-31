package com.examsystem.modules.retention;

import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.importjob.entity.ImportTask;
import com.examsystem.modules.importjob.repository.ImportTaskRepository;
import com.examsystem.modules.organization.entity.EmployeeCredentialBatch;
import com.examsystem.modules.organization.repository.EmployeeCredentialBatchRepository;
import com.examsystem.modules.report.entity.ExportJob;
import com.examsystem.modules.report.repository.ExportJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    private final ImportTaskRepository importTaskRepository;
    private final ExportJobRepository exportJobRepository;
    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;
    private final int importConfirmDays;
    private final int importFileDays;
    private final int credentialHours;
    private final int examRecordDays;
    private final int practiceRecordDays;
    private final int auditRecordDays;

    public RetentionService(
            ImportTaskRepository importTaskRepository,
            ExportJobRepository exportJobRepository,
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            AuditService auditService,
            JdbcTemplate jdbcTemplate,
            @Value("${exam.retention.import-confirm-days:30}") int importConfirmDays,
            @Value("${exam.retention.import-file-days:180}") int importFileDays,
            @Value("${exam.retention.credential-hours:24}") int credentialHours,
            @Value("${exam.retention.exam-record-days:1825}") int examRecordDays,
            @Value("${exam.retention.practice-record-days:730}") int practiceRecordDays,
            @Value("${exam.retention.audit-record-days:1825}") int auditRecordDays
    ) {
        this.importTaskRepository = importTaskRepository;
        this.exportJobRepository = exportJobRepository;
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
        this.importConfirmDays = importConfirmDays;
        this.importFileDays = importFileDays;
        this.credentialHours = credentialHours;
        this.examRecordDays = Math.max(examRecordDays, 1825);
        this.practiceRecordDays = Math.max(practiceRecordDays, 730);
        this.auditRecordDays = auditRecordDays;
    }

    @Transactional
    public void purgeExpired() {
        Instant now = Instant.now();
        expireImportConfirmations(now);
        purgeExamRecords(now);
        purgePracticeAndMockRecords(now);
        auditService.expireBefore(cutoff(now, 5, auditRecordDays).toInstant());
        deleteImportFiles(now);
        deleteExportFiles(now);
        deleteCredentialFiles(now);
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

    private void deleteImportFiles(Instant now) {
        Instant cutoff = now.minus(importFileDays, ChronoUnit.DAYS);
        List<ImportTask> tasks = importTaskRepository.findByFileKeyIsNotNullAndLastActivityAtBefore(cutoff);
        int deleted = 0;
        for (ImportTask task : tasks) {
            if (!deleteFile(task.getFileKey())) continue;
            task.setFileKey(null);
            // Only the counts and task metadata outlive the workbook and its error report.
            task.setPreviewJson("{\"validRows\":[],\"errorRows\":[]}");
            importTaskRepository.save(task);
            deleted++;
        }
        if (deleted > 0) {
            auditService.log(
                    "retention.import.file",
                    "ImportTask",
                    null,
                    null,
                    Map.of("deletedFiles", deleted),
                    "RET-01 导入文件超过 " + importFileDays + " 天"
            );
            log.info("Cleared {} import file objects older than {} days", deleted, importFileDays);
        }
    }

    private void deleteExportFiles(Instant now) {
        List<ExportJob> jobs = exportJobRepository.findByFileKeyIsNotNullAndExpiresAtBefore(now);
        int deleted = 0;
        for (ExportJob job : jobs) {
            if (!deleteFile(job.getFileKey())) continue;
            job.setFileKey(null);
            if ("completed".equals(job.getStatus())) {
                job.setStatus("expired");
            }
            exportJobRepository.save(job);
            deleted++;
        }
        if (deleted > 0) {
            auditService.log(
                    "retention.export.file",
                    "ExportJob",
                    null,
                    null,
                    Map.of("deletedFiles", deleted),
                    "RET-01 导出文件已过期"
            );
            log.info("Cleared {} export file objects", deleted);
        }
    }

    private void deleteCredentialFiles(Instant now) {
        Instant cutoff = now.minus(credentialHours, ChronoUnit.HOURS);
        List<EmployeeCredentialBatch> batches = credentialBatchRepository.findByFileKeyIsNotNull();
        int deleted = 0;
        for (EmployeeCredentialBatch batch : batches) {
            boolean expired = batch.getExpiresAt() != null && batch.getExpiresAt().isBefore(now);
            boolean downloaded = batch.getDownloadedAt() != null;
            boolean aged = batch.getCreatedAt() != null && batch.getCreatedAt().isBefore(cutoff);
            if (!expired && !downloaded && !aged) {
                continue;
            }
            if (!deleteFile(batch.getFileKey())) continue;
            batch.setFileKey(null);
            credentialBatchRepository.save(batch);
            deleted++;
        }
        if (deleted > 0) {
            auditService.log(
                    "retention.credential.file",
                    "EmployeeCredentialBatch",
                    null,
                    null,
                    Map.of("deletedFiles", deleted),
                    "ACC-02 凭据文件到期或已下载后清理；不进入备份目录"
            );
            log.info("Cleared {} credential file objects", deleted);
        }
    }

    private Timestamp cutoff(Instant now, int years, int days) {
        Instant anniversary = now.atZone(java.time.ZoneOffset.UTC).minusYears(years).toInstant();
        Instant configured = now.minus(days, ChronoUnit.DAYS);
        return Timestamp.from(anniversary.isBefore(configured) ? anniversary : configured);
    }

    private void purgeExamRecords(Instant now) {
        Timestamp cutoff = cutoff(now, 5, examRecordDays);
        String stale = """
                SELECT a.id FROM exam_attempts a JOIN exams e ON a.exam_id=e.id
                WHERE e.lifecycle IN ('ended', 'cancelled') AND e.closed_at < ?
                """;
        int answers = deleteChildren("exam_answers", "exam_attempt_id", stale, cutoff);
        int results = deleteChildren("exam_results", "exam_attempt_id", stale, cutoff);
        int items = deleteChildren("exam_paper_items", "exam_attempt_id", stale, cutoff);
        int attempts = deleteChildren("exam_attempts", "id", stale, cutoff);
        if (attempts > 0) {
            auditService.log("retention.exam.records", "ExamAttempt", null, null,
                    Map.of("attempts", attempts, "answers", answers, "results", results, "paperItems", items),
                    "考试已结束或取消且超过保留期");
        }
    }

    private void purgePracticeAndMockRecords(Instant now) {
        Timestamp cutoff = cutoff(now, 2, practiceRecordDays);
        String practice = """
                SELECT s.id FROM practice_sessions s WHERE s.status IN ('completed','finished','abandoned')
                AND COALESCE(s.finished_at, s.created_at) < ?
                AND NOT EXISTS (SELECT 1 FROM practice_answers a
                    WHERE a.practice_session_id=s.id AND a.answered_at >= ?)
                """;
        String mock = """
                SELECT m.id FROM mock_attempts m WHERE m.status IN ('completed','abandoned','terminated')
                AND COALESCE(m.terminated_at, m.created_at) < ?
                AND NOT EXISTS (SELECT 1 FROM mock_answers a WHERE a.mock_attempt_id=m.id AND a.confirmed_at >= ?)
                AND NOT EXISTS (SELECT 1 FROM mock_results r WHERE r.mock_attempt_id=m.id AND r.created_at >= ?)
                """;
        deleteChildren("practice_answers", "practice_session_id", practice, cutoff, cutoff);
        deleteChildren("practice_session_items", "practice_session_id", practice, cutoff, cutoff);
        int sessions = deleteChildren("practice_sessions", "id", practice, cutoff, cutoff);
        deleteChildren("mock_answers", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        deleteChildren("mock_results", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        deleteChildren("mock_paper_items", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        int attempts = deleteChildren("mock_attempts", "id", mock, cutoff, cutoff, cutoff);
        int wrong = jdbcTemplate.update("""
                DELETE FROM wrong_book_entries WHERE updated_at < ? AND
                (status='cleared' OR employee_id IN (SELECT id FROM employees WHERE status='disabled' AND updated_at < ?))
                """, cutoff, cutoff);
        if (sessions + attempts + wrong > 0) {
            auditService.log("retention.practice.records", "PracticeSession", null, null,
                    Map.of("practiceSessions", sessions, "mockAttempts", attempts, "wrongBook", wrong),
                    "练习和模拟历史超过保留期");
        }
    }

    private int deleteChildren(String table, String key, String stale, Timestamp... limits) {
        return jdbcTemplate.update("DELETE FROM " + table + " WHERE " + key + " IN (" + stale + ")", (Object[]) limits);
    }

    private boolean deleteFile(String fileKey) {
        try {
            fileStore.delete(fileKey);
            return true;
        } catch (RuntimeException e) {
            log.warn("Object removal failed; retaining reference for retry ({})", e.getClass().getSimpleName());
            return false;
        }
    }
}
