package com.examsystem.modules.report;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.report.dto.ExportCreated;
import com.examsystem.modules.report.dto.ExportStatus;
import com.examsystem.modules.report.entity.ExportJob;
import com.examsystem.modules.report.repository.ExportJobRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
public class ReportExportService {

    record ExportRequested(String jobId) {
    }

    private final ExportJobRepository jobs;
    private final ExamRepository exams;
    private final AuditService audit;
    private final FileStore fileStore;
    private final ApplicationEventPublisher events;

    public ReportExportService(ExportJobRepository jobs, ExamRepository exams, AuditService audit,
                               FileStore fileStore, ApplicationEventPublisher events) {
        this.jobs = jobs;
        this.exams = exams;
        this.audit = audit;
        this.fileStore = fileStore;
        this.events = events;
    }

    @Transactional
    public ExportCreated createExport(String examId) {
        SecurityUtils.requireAdmin();
        requireExportableExam(examId);
        ExportJob job = new ExportJob();
        job.setId(IdGenerator.newId("exp"));
        job.setExamId(examId);
        job.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        jobs.save(job);
        audit.log("export.create", "ExportJob", job.getId(), null, Map.of("examId", examId), null);
        events.publishEvent(new ExportRequested(job.getId()));
        return new ExportCreated(job.getId(), job.getStatus());
    }

    public ExportStatus getExportJob(String jobId) {
        SecurityUtils.requireAdmin();
        ExportJob job = requireJob(jobId);
        return new ExportStatus(job.getId(), job.getStatus(),
                "/admin/exports/" + job.getId() + "/download", job.getExpiresAt());
    }

    public Resource downloadExport(String jobId) {
        SecurityUtils.requireAdmin();
        ExportJob job = requireJob(jobId);
        Exam exam = requireExportableExam(job.getExamId());
        if (job.getExpiresAt() != null && !job.getExpiresAt().isAfter(Instant.now())) {
            throw BusinessException.of(ErrorCode.REP_EXPORT_EXPIRED, "导出文件已过期，请重新导出", 410);
        }
        if (!ExportJob.COMPLETED.equals(job.getStatus()) || job.getFileKey() == null) {
            throw BusinessException.of(ErrorCode.REP_EXPORT_NOT_READY, "导出尚未完成", 422);
        }
        if ("cancelled".equals(exam.getLifecycle()) && !job.getFileKey().endsWith(ExportJob.HISTORY_SUFFIX)) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "考试已取消，请重新导出历史记录", 409);
        }
        Resource resource = fileStore.read(job.getFileKey())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导出文件不存在", 404));
        audit.log("export.download", "ExportJob", jobId, null, Map.of("examId", job.getExamId()), null);
        return resource;
    }

    private ExportJob requireJob(String jobId) {
        return jobs.findById(jobId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导出任务不存在", 404));
    }

    private Exam requireExportableExam(String examId) {
        Exam exam = exams.findById(examId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
        if (exam.isResultLocked() && !"cancelled".equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "成绩已锁定，暂停导出", 409);
        }
        return exam;
    }
}
