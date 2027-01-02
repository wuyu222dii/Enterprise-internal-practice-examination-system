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
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Service
class FileRetentionService {

    private static final Logger log = LoggerFactory.getLogger(FileRetentionService.class);

    private final ImportTaskRepository importTaskRepository;
    private final ExportJobRepository exportJobRepository;
    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final AuditService auditService;
    private final int importFileDays;
    private final int credentialHours;

    FileRetentionService(
            ImportTaskRepository importTaskRepository,
            ExportJobRepository exportJobRepository,
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            AuditService auditService,
            @Value("${exam.retention.import-file-days:180}") int importFileDays,
            @Value("${exam.retention.credential-hours:24}") int credentialHours
    ) {
        this.importTaskRepository = importTaskRepository;
        this.exportJobRepository = exportJobRepository;
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.auditService = auditService;
        this.importFileDays = importFileDays;
        this.credentialHours = credentialHours;
    }

    void purgeExpired(Instant now) {
        deleteImportFiles(now);
        deleteExportFiles(now);
        deleteCredentialFiles(now);
    }

    private void deleteImportFiles(Instant now) {
        Instant cutoff = now.minus(importFileDays, ChronoUnit.DAYS);
        List<ImportTask> tasks = importTaskRepository.findByFileKeyIsNotNullAndLastActivityAtBefore(cutoff);
        int deleted = 0;
        for (ImportTask task : tasks) {
            if (!deleteFile(task.getFileKey())) {
                continue;
            }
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
            if (!deleteFile(job.getFileKey())) {
                continue;
            }
            job.setFileKey(null);
            if (ExportJob.COMPLETED.equals(job.getStatus())) {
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
            if (!deleteFile(batch.getFileKey())) {
                continue;
            }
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
