package com.examsystem.modules.report;

import com.examsystem.common.ExcelCellHelper;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.ExamLifecycleSupport;
import com.examsystem.modules.exam.ExamScores;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.report.entity.ExportJob;
import com.examsystem.modules.report.repository.ExportJobRepository;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
public class ExportJobRunner {

    private static final Logger log = LoggerFactory.getLogger(ExportJobRunner.class);

    private static final int PAGE_SIZE = 100;
    /** Rows kept in memory per sheet before being flushed to the temporary file. */
    private static final int SXSSF_WINDOW = 200;

    private static final String[] SUMMARY_HEADERS = {
            "员工姓名", "工号", "部门快照", "考试名称", "参与状态",
            "官方得分", "满分", "是否通过", "官方尝试序号",
            "开始时间", "提交时间", "有效答题用时(秒)",
            "有效尝试次数", "总尝试次数", "无有效成绩标识"
    };

    private static final String[] ATTEMPT_HEADERS = {
            "员工姓名", "工号", "部门快照", "考试名称", "尝试序号",
            "尝试状态", "是否有效", "是否官方尝试", "作废/终止原因",
            "开始时间", "到期时间", "提交时间", "提交原因",
            "平台故障补时(秒)", "有效答题用时(秒)",
            "本次得分", "是否达到及格分", "正确题数", "错误题数", "未答题数"
    };

    private final ExportJobRepository exportJobRepository;
    private final ExamRepository examRepository;
    private final ExamScores scores;
    private final ExamLifecycleSupport lifecycleSupport;
    private final FileStore fileStore;
    private final AuditService auditService;

    public ExportJobRunner(
            ExportJobRepository exportJobRepository,
            ExamRepository examRepository,
            ExamScores scores,
            ExamLifecycleSupport lifecycleSupport,
            AuditService auditService,
            FileStore fileStore
    ) {
        this.exportJobRepository = exportJobRepository;
        this.examRepository = examRepository;
        this.scores = scores;
        this.lifecycleSupport = lifecycleSupport;
        this.fileStore = fileStore;
        this.auditService = auditService;
    }

    /**
     * Runs outside a surrounding transaction on purpose: a capacity-scale export streams tens of
     * thousands of rows and must not hold a database transaction open for minutes.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void runExport(ReportExportService.ExportRequested request) {
        String jobId = request.jobId();
        ExportJob job = exportJobRepository.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("Export job {} disappeared before it could run", jobId);
            return;
        }
        try {
            Exam exam = examRepository.findById(job.getExamId()).orElseThrow();
            boolean cancelled = "cancelled".equals(exam.getLifecycle());
            if (exam.isResultLocked() && !cancelled) {
                throw new IllegalStateException("成绩已锁定，暂停导出");
            }
            String fileKey = "exports/" + job.getId() + (cancelled ? ExportJob.HISTORY_SUFFIX : ".xlsx");
            fileStore.write(fileKey, out -> writeWorkbook(out, exam));
            job.setFileKey(fileKey);
            job.setExpiresAt(Instant.now().plus(Duration.ofHours(24)));
            job.setStatus(ExportJob.COMPLETED);
        } catch (Exception e) {
            log.warn("Export job {} failed: {}", jobId, e.getClass().getSimpleName());
            job.setStatus("failed");
        }
        exportJobRepository.save(job);
        auditService.logAs(null, "system", "export.generate", "ExportJob", jobId,
                ExportJob.COMPLETED.equals(job.getStatus()) ? "success" : "failure", "examId=" + job.getExamId());
    }

    private void writeWorkbook(OutputStream out, Exam exam) throws IOException {
        WorkbookContext context = new WorkbookContext(exam, lifecycleSupport.resolveLifecycle(exam),
                scores.passingScore(exam));
        boolean cancelled = context.cancelled();
        SXSSFWorkbook workbook = new SXSSFWorkbook(SXSSF_WINDOW);
        try {
            Sheet summary = workbook.createSheet(cancelled ? "已取消考试历史汇总" : "官方成绩汇总");
            writeHeader(summary, SUMMARY_HEADERS);
            Sheet details = workbook.createSheet(cancelled ? "已取消考试历史明细" : "全部尝试明细");
            writeHeader(details, ATTEMPT_HEADERS);
            int summaryIndex = 1, detailIndex = 1, index = 0;
            Page<ExamScores.Row> page;
            do {
                page = scores.page(exam, PageRequest.of(index++, PAGE_SIZE));
                for (ExamScores.Row score : page) {
                    ExamScores.Employee person = score.employee();
                    ExamAttempt official = cancelled ? null : person.officialAttempt();
                    writeSummary(summary.createRow(summaryIndex++), score.assignment(), person, official, context);
                    for (ExamAttempt attempt : person.attempts()) {
                        writeDetail(details.createRow(detailIndex++), score.assignment(), attempt,
                                person.result(attempt), attempt == official, context);
                    }
                }
            } while (page.hasNext());
            workbook.write(out);
        } finally {
            try {
                workbook.close();
            } finally {
                workbook.dispose();
            }
        }
    }

    private record WorkbookContext(Exam exam, String lifecycle, BigDecimal threshold) {
        boolean cancelled() {
            return "cancelled".equals(lifecycle);
        }
    }

    private void writeSummary(Row row, ExamAssignment assignment, ExamScores.Employee person,
                              ExamAttempt official, WorkbookContext context) {
        writeIdentity(row, assignment, context.exam());
        String status = person.participationStatus(context.lifecycle());
        setText(row, 4, status);
        if (official != null) {
            ExamResult result = person.officialResult();
            setNumber(row, 5, result.getTotalScore());
            setNumber(row, 6, result.getMaxScore());
            writeConclusion(row, 7, result, context.threshold());
            setNumber(row, 8, official.getAttemptNumber());
            setText(row, 9, formatInstant(official.getStartedAt()));
            setText(row, 10, formatInstant(official.getSubmittedAt()));
            setNumber(row, 11, ExamScores.effectiveSeconds(official));
        }
        setNumber(row, 12, context.cancelled() ? 0 : person.validAttempts());
        setNumber(row, 13, person.totalAttempts());
        if (context.cancelled()) {
            setText(row, 14, "已取消，不计入官方统计");
        } else if (official == null) {
            setText(row, 14, person.totalAttempts() == 0 ? status : "无有效成绩");
        } else if (context.threshold() == null) {
            setText(row, 14, "及格线待核对");
        }
    }

    private void writeDetail(Row detail, ExamAssignment assignment, ExamAttempt attempt,
                             ExamResult result, boolean official, WorkbookContext context) {
        writeIdentity(detail, assignment, context.exam());
        setNumber(detail, 4, attempt.getAttemptNumber());
        setText(detail, 5, attempt.getAttemptStatus());
        setText(detail, 6, !context.cancelled() && ExamScores.valid(attempt, result) ? "是" : "否");
        setText(detail, 7, official ? "是" : "否");
        setText(detail, 8, attempt.getVoidReason());
        setText(detail, 9, formatInstant(attempt.getStartedAt()));
        setText(detail, 10, formatInstant(attempt.getExpiresAt()));
        setText(detail, 11, formatInstant(attempt.getSubmittedAt()));
        setText(detail, 12, attempt.getSubmitReason());
        setNumber(detail, 13, attempt.getCompensationSeconds());
        setNumber(detail, 14, ExamScores.effectiveSeconds(attempt));
        if (result != null) {
            setNumber(detail, 15, result.getTotalScore());
            writeConclusion(detail, 16, result, context.threshold());
            writeAnswerCounts(detail, result);
        }
    }

    private void writeIdentity(Row row, ExamAssignment assignment, Exam exam) {
        setText(row, 0, assignment.getDisplayNameSnapshot());
        setText(row, 1, assignment.getEmployeeNoSnapshot());
        setText(row, 2, assignment.getDepartmentPathSnapshot());
        setText(row, 3, exam.getTitle());
    }

    private void writeConclusion(Row row, int column, ExamResult result, BigDecimal threshold) {
        Boolean passed = ExamScores.passed(result, threshold);
        if (passed != null) {
            setText(row, column, passed ? "通过" : "未通过");
        }
    }

    private void writeAnswerCounts(Row row, ExamResult result) {
        int correct = 0, wrong = 0, blank = 0;
        for (Map<String, Object> detail : JsonHelper.toMapList(result.getDetailJson())) {
            if (!(detail.get("userAnswer") instanceof List<?> answer) || answer.isEmpty()) {
                blank++;
            } else if (Boolean.TRUE.equals(detail.get("isCorrect"))) {
                correct++;
            } else {
                wrong++;
            }
        }
        setNumber(row, 17, correct);
        setNumber(row, 18, wrong);
        setNumber(row, 19, blank);
    }

    private void writeHeader(Sheet sheet, String[] headers) {
        Row header = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            header.createCell(i).setCellValue(headers[i]);
        }
    }

    private void setText(Row row, int column, String value) {
        row.createCell(column).setCellValue(ExcelCellHelper.sanitize(value != null ? value : ""));
    }

    private void setNumber(Row row, int column, Number value) {
        if (value != null) {
            row.createCell(column).setCellValue(value.doubleValue());
        }
    }

    private static String formatInstant(Instant instant) {
        return instant != null ? instant.toString() : "";
    }
}
