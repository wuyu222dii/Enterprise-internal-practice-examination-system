package com.examsystem.modules.importjob;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.ExcelCellHelper;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.importjob.entity.ImportTask;
import com.examsystem.modules.importjob.repository.ImportTaskRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.dto.CreateQuestionRequest;
import com.examsystem.modules.question.dto.QuestionVersionInput;
import com.examsystem.security.SecurityUtils;
import org.apache.poi.ss.usermodel.DataValidation;
import org.springframework.beans.factory.annotation.Value;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Locale;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ImportService {

    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final String[] TEMPLATE_HINTS = {
            "必填，同一题库下名称唯一", "选填，必须属于本行分类", "单选、多选、判断或解答题",
            "必填，纯文本，可换行", "单选和多选必填", "单选和多选必填",
            "选填，选项须连续", "选填，选项须连续", "单选 A，多选 A,C，判断 正确或错误，解答题填参考答案",
            "选填，纯文本，可换行", "简单、中等或困难，留空默认为中等", "大于 0，最多两位小数，留空默认为 1",
            "仅解答题可填。每行一个额外答案，匹配任意一个即可得分"
    };

    private static final Set<String> CANCELLABLE = Set.of("preview_ready", "needs_revalidation");
    private static final Set<String> REVALIDATABLE = Set.of("preview_ready", "needs_revalidation", "expired");

    private final ImportTaskRepository importTaskRepository;
    private final QuestionService questionService;
    private final AuditService auditService;
    private final FileStore fileStore;
    private final IdempotencyService idempotency;
    private final int confirmDays;

    // A stale preview is a committed state transition. All errors during writes must roll back.
    private static final class StalePreview extends BusinessException {
        private StalePreview(String message) {
            super(ErrorCode.IMP_PREVIEW_STALE, message, 409);
        }
    }

    public ImportService(
            ImportTaskRepository importTaskRepository,
            QuestionService questionService,
            AuditService auditService,
            FileStore fileStore,
            IdempotencyService idempotency,
            @Value("${exam.retention.import-confirm-days:30}") int confirmDays
    ) {
        this.importTaskRepository = importTaskRepository;
        this.questionService = questionService;
        this.auditService = auditService;
        this.fileStore = fileStore;
        this.idempotency = idempotency;
        this.confirmDays = confirmDays;
    }

    public byte[] downloadTemplate(String questionBankId) {
        SecurityUtils.requireAdmin();
        questionService.requireActiveBank(questionBankId);
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("题目");
            Row header = sheet.createRow(0);
            sheet.createFreezePane(0, 1);
            var helper = sheet.getDataValidationHelper();
            for (int i = 0; i < QuestionImportParser.STANDARD_HEADERS.size(); i++) {
                header.createCell(i).setCellValue(QuestionImportParser.STANDARD_HEADERS.get(i));
                sheet.setColumnWidth(i, (i == 3 || i == 9 ? 48 : 19) * 256);
                var cells = new org.apache.poi.ss.util.CellRangeAddressList(1, QuestionImportParser.MAX_ROWS, i, i);
                var constraint = i == 2 ? helper.createExplicitListConstraint(new String[]{"单选", "多选", "判断", "解答题"})
                        : i == 10 ? helper.createExplicitListConstraint(new String[]{"简单", "中等", "困难"})
                        : helper.createCustomConstraint("TRUE");
                DataValidation rule = helper.createValidation(constraint, cells);
                rule.createPromptBox(QuestionImportParser.STANDARD_HEADERS.get(i), TEMPLATE_HINTS[i]);
                rule.setShowPromptBox(true);
                sheet.addValidationData(rule);
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate template", e);
        }
    }

    public PageDto<Map<String, Object>> listTasks(int page, int pageSize, String questionBankId, String status) {
        SecurityUtils.requireAdmin();
        PageRequest pageable = PageRequest.of(page - 1, pageSize);
        String bank = blankToNull(questionBankId);
        String st = blankToNull(status);
        Page<ImportTask> result;
        if (bank != null && st != null) {
            result = importTaskRepository.findByQuestionBankIdAndStatusOrderByCreatedAtDesc(bank, st, pageable);
        } else if (bank != null) {
            result = importTaskRepository.findByQuestionBankIdOrderByCreatedAtDesc(bank, pageable);
        } else if (st != null) {
            result = importTaskRepository.findByStatusOrderByCreatedAtDesc(st, pageable);
        } else {
            result = importTaskRepository.findAllByOrderByCreatedAtDesc(pageable);
        }
        return new PageDto<>(result.getContent().stream().map(this::toDto).toList(),
                result.getTotalElements(), page, pageSize);
    }

    @Transactional
    public Map<String, Object> createTask(MultipartFile file, String questionBankId) {
        SecurityUtils.requireAdmin();
        questionService.requireActiveBank(questionBankId);
        String name = file.getOriginalFilename();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".xlsx") || file.isEmpty()) {
            throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "请选择非空的 .xlsx 文件", 422);
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw BusinessException.of(ErrorCode.IMP_FILE_TOO_LARGE, "文件超过 10MB 限制", 422);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "无法读取上传文件", 422);
        }
        QuestionImportParser.ParseResult parseResult = QuestionImportParser.parse(new ByteArrayInputStream(bytes));

        ImportTask task = new ImportTask();
        task.setId(IdGenerator.newId("imp"));
        task.setQuestionBankId(questionBankId);
        task.setStatus("preview_ready");
        String storedKey = "imports/" + task.getId() + ".xlsx";
        task.setFileKey(storedKey);
        task.setConfirmToken(UUID.randomUUID().toString().replace("-", ""));
        applyPreview(task, parseResult);
        task.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        fileStore.write(storedKey, out -> out.write(bytes));
        task.setCreatedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        task.setLastActivityAt(task.getCreatedAt());
        task = importTaskRepository.saveAndFlush(task);
        logTask("import.upload", task);
        logTask("import.validate", task);
        return toDto(task);
    }

    @Transactional
    public Map<String, Object> getTask(String id) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        expireIfStale(task);
        return toDto(task);
    }

    @Transactional
    public Map<String, Object> getPreview(String id) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        expireIfStale(task);
        Map<String, Object> preview = new HashMap<>(JsonHelper.toMap(task.getPreviewJson()));
        preview.put("taskId", task.getId());
        preview.put("status", task.getStatus());
        preview.put("confirmToken", "preview_ready".equals(task.getStatus()) ? task.getConfirmToken() : null);
        preview.put("importableCount", task.getImportableCount());
        preview.put("errorCount", task.getErrorCount());
        preview.put("totalCount", task.getImportableCount() + task.getErrorCount());
        preview.put("lastActivityAt", task.getLastActivityAt());
        preview.put("previewExpiresAt", task.getLastActivityAt().plus(confirmDays, ChronoUnit.DAYS));
        preview.putIfAbsent("pendingHierarchy", Map.of());
        return preview;
    }

    @Transactional(noRollbackFor = StalePreview.class)
    public Map<String, Object> confirm(String id, String confirmToken, Map<String, Object> hierarchyConfirm,
                                       String idempotencyKey) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        String scope = "import:confirm:" + id;
        if ("completed".equals(task.getStatus())) {
            boolean retry = idempotencyKey != null && !idempotencyKey.isBlank()
                    && idempotency.find(idempotencyKey, scope, Object.class).isPresent();
            logTask("import.confirm.repeat", task);
            if (retry) return result(task);
        }
        expireIfStale(task);
        if ("expired".equals(task.getStatus())) {
            throw new StalePreview("任务已过期，不可确认");
        }
        if (!"preview_ready".equals(task.getStatus())) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "任务状态不允许确认", 409);
        }
        if (task.getConfirmToken() == null || !confirmToken.equals(task.getConfirmToken())) {
            throw BusinessException.of(ErrorCode.IMP_PREVIEW_STALE, "确认令牌无效或已过期", 409);
        }
        boolean active = "active".equals(questionService.lockBank(task.getQuestionBankId()).getStatus());
        Map<String, Object> originalPreview = JsonHelper.toMap(task.getPreviewJson());
        List<Map<String, Object>> originalValid = rows(originalPreview, "validRows");
        Map<String, Object> working = preparePreview(task.getQuestionBankId(), readFile(task));
        Map<String, Object> pending = hierarchy(working);
        if (!active || !originalPreview.containsKey("pendingHierarchy")
                || !QuestionImportDeduper.rowIdentities(originalValid).equals(
                        QuestionImportDeduper.rowIdentities(rows(working, "validRows")))
                || !pending.equals(hierarchy(originalPreview))
                || !rows(originalPreview, "errorRows").equals(rows(working, "errorRows"))) {
            task.setStatus("needs_revalidation");
            task.setConfirmToken(null);
            task.setLastActivityAt(Instant.now());
            logTask("import.confirm.stale", task);
            throw new StalePreview("题库、分类或知识点已变化，请重新校验");
        }
        if (originalValid.isEmpty()) throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "没有可导入行", 409);
        if (hasPendingHierarchy(pending) && !isHierarchyConfirmed(hierarchyConfirm)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "存在未知分类或知识点，请确认后再导入", 422);
        }

        Map<String, String> categoryIds = new HashMap<>();
        Map<String, String> knowledgePointIds = new HashMap<>();
        String defaultCategoryId = null;
        List<CreateQuestionRequest> requests = new ArrayList<>(originalValid.size());
        for (Map<String, Object> row : originalValid) {
            String categoryName = blankToNull(row.get("categoryName"));
            String categoryId;
            if (categoryName == null) {
                if (defaultCategoryId == null) {
                    defaultCategoryId = questionService.getOrCreateDefaultCategory(task.getQuestionBankId());
                }
                categoryId = defaultCategoryId;
            } else {
                categoryId = categoryIds.computeIfAbsent(categoryName,
                        name -> questionService.getOrCreateCategory(task.getQuestionBankId(), name));
            }
            String knowledgePointName = blankToNull(row.get("knowledgePointName"));
            String knowledgePointId = null;
            if (knowledgePointName != null) {
                String kpKey = categoryId + "\n" + knowledgePointName;
                knowledgePointId = knowledgePointIds.computeIfAbsent(kpKey,
                        ignored -> questionService.getOrCreateKnowledgePoint(categoryId, knowledgePointName));
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> options = row.get("options") instanceof List<?> list
                    ? (List<Map<String, Object>>) list : List.of();
            List<String> standardAnswer = row.get("standardAnswer") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.of();
            QuestionVersionInput version = new QuestionVersionInput(
                    String.valueOf(row.get("type")),
                    String.valueOf(row.get("stem")),
                    options,
                    standardAnswer,
                    blankToNull(row.get("explanation")),
                    row.get("difficulty") != null ? String.valueOf(row.get("difficulty")) : "medium",
                    toScore(row.get("defaultScore"))
            );
            requests.add(new CreateQuestionRequest(categoryId, knowledgePointId, version));
        }
        int imported = questionService.createQuestions(task.getQuestionBankId(), requests);
        if (imported != task.getImportableCount()) throw new IllegalStateException("导入数量与预览不一致");
        task.setStatus("completed");
        task.setCompletedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        task.setLastActivityAt(task.getCompletedAt());
        task.setConfirmToken(null);
        importTaskRepository.save(task);
        logTask("import.confirm", task);
        Map<String, Object> result = result(task);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) idempotency.store(idempotencyKey, scope, result);
        return result;
    }

    private static Map<String, Object> result(ImportTask task) {
        return Map.of("taskId", task.getId(), "status", task.getStatus(), "importedCount", task.getImportableCount(),
                "completedAt", task.getCompletedAt());
    }

    @Transactional(noRollbackFor = StalePreview.class)
    public void cancel(String id) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        expireIfStale(task);
        if ("expired".equals(task.getStatus())) throw new StalePreview("任务已过期，不可取消");
        if (!CANCELLABLE.contains(task.getStatus())) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "当前状态不可取消", 409);
        }
        task.setStatus("cancelled");
        logTask("import.cancel", task);
        task.setConfirmToken(null);
        importTaskRepository.save(task);
    }

    @Transactional
    public void revalidate(String id) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        expireIfStale(task);
        if (!REVALIDATABLE.contains(task.getStatus())) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "当前状态不可重新校验", 409);
        }
        QuestionImportParser.ParseResult parseResult = readFile(task);
        questionService.requireActiveBank(task.getQuestionBankId());
        applyPreview(task, parseResult);
        task.setLastActivityAt(Instant.now());
        task.setStatus("preview_ready");
        task.setConfirmToken(UUID.randomUUID().toString().replace("-", ""));
        importTaskRepository.save(task);
        logTask("import.validate", task);
    }

    private QuestionImportParser.ParseResult readFile(ImportTask task) {
        if (task.getFileKey() == null || task.getFileKey().isBlank()) {
            throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "导入文件已清理，无法重新校验", 422);
        }
        Resource resource = fileStore.read(task.getFileKey())
                .orElseThrow(() -> BusinessException.of(ErrorCode.IMP_FILE_INVALID, "导入文件不存在，无法重新校验", 422));
        try (InputStream inputStream = resource.getInputStream()) {
            return QuestionImportParser.parse(inputStream);
        } catch (IOException e) {
            throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "无法读取导入文件", 422);
        }
    }

    @Transactional
    public byte[] downloadErrors(String id) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        expireIfStale(task);
        if (task.getFileKey() == null) throw BusinessException.of(ErrorCode.NOT_FOUND, "导入文件和错误报告已清理", 404);
        Map<String, Object> preview = JsonHelper.toMap(task.getPreviewJson());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> errorRows = (List<Map<String, Object>>) preview.getOrDefault("errorRows", List.of());
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("errors");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("sheetName");
            header.createCell(1).setCellValue("rowNum");
            header.createCell(2).setCellValue("errorType");
            header.createCell(3).setCellValue("field");
            header.createCell(4).setCellValue("stemSummary");
            header.createCell(5).setCellValue("message");
            int rowIdx = 1;
            for (Map<String, Object> error : errorRows) {
                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("sheetName"))));
                row.createCell(1).setCellValue(error.get("rowNum") instanceof Number n ? n.intValue() : 0);
                row.createCell(2).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("errorType"))));
                row.createCell(3).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("field"))));
                row.createCell(4).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("stemSummary"))));
                row.createCell(5).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("message"))));
            }
            workbook.write(out);
            task.setLastActivityAt(Instant.now());
            logTask("import.errors.download", task);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate error report", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> preview, String key) {
        return (List<Map<String, Object>>) preview.getOrDefault(key, List.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hierarchy(Map<String, Object> preview) {
        return (Map<String, Object>) preview.getOrDefault("pendingHierarchy", Map.of());
    }

    private Map<String, Object> preparePreview(String bankId, QuestionImportParser.ParseResult parseResult) {
        Map<String, Object> preview = parseResult.preview();
        QuestionImportDeduper.apply(preview, questionService.latestForImport(bankId));
        var valid = rows(preview, "validRows");
        preview.put("totalCount", valid.size() + rows(preview, "errorRows").size());
        preview.put("pendingHierarchy", buildPendingHierarchy(bankId, valid));
        return preview;
    }

    private void applyPreview(ImportTask task, QuestionImportParser.ParseResult parseResult) {
        Map<String, Object> preview = preparePreview(task.getQuestionBankId(), parseResult);
        task.setTemplateVersion(String.valueOf(preview.get("templateVersion")));
        task.setImportableCount(rows(preview, "validRows").size());
        task.setErrorCount(rows(preview, "errorRows").size());
        task.setPreviewJson(JsonHelper.toJson(preview));
    }

    private void logTask(String event, ImportTask task) {
        auditService.log(event, "ImportTask", task.getId(), null, toDto(task), null);
    }

    private void expireIfStale(ImportTask task) {
        if (task.getLastActivityAt() != null
                && CANCELLABLE.contains(task.getStatus())
                && !task.getLastActivityAt().isAfter(Instant.now().minus(confirmDays, ChronoUnit.DAYS))) {
            task.setStatus("expired");
            task.setConfirmToken(null);
            importTaskRepository.save(task);
        }
    }

    private ImportTask getTaskEntity(String id) {
        return importTaskRepository.findByIdForUpdate(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导题任务不存在", 404));
    }

    private Map<String, Object> toDto(ImportTask task) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", task.getId());
        dto.put("questionBankId", task.getQuestionBankId());
        dto.put("status", task.getStatus());
        dto.put("importableCount", task.getImportableCount());
        dto.put("errorCount", task.getErrorCount());
        dto.put("totalCount", task.getImportableCount() + task.getErrorCount());
        dto.put("createdAt", task.getCreatedAt());
        dto.put("createdBy", task.getCreatedBy());
        dto.put("lastActivityAt", task.getLastActivityAt());
        dto.put("templateVersion", task.getTemplateVersion());
        dto.put("importedCount", "completed".equals(task.getStatus()) ? task.getImportableCount() : 0);
        dto.put("completedAt", task.getCompletedAt());
        dto.put("fileAvailable", task.getFileKey() != null);
        dto.put("confirmAllowed", "preview_ready".equals(task.getStatus())
                && task.getImportableCount() > 0 && task.getConfirmToken() != null);
        return dto;
    }

    private Map<String, Object> buildPendingHierarchy(String bankId, List<Map<String, Object>> validRows) {
        Set<String> seenCategories = new LinkedHashSet<>();
        Set<String> categories = new LinkedHashSet<>();
        List<Map<String, String>> knowledgePoints = new ArrayList<>();
        Set<String> seenKp = new LinkedHashSet<>();
        for (Map<String, Object> row : validRows) {
            String categoryName = blankToNull(row.get("categoryName"));
            if (categoryName != null && seenCategories.add(categoryName) && !questionService.categoryExists(bankId, categoryName)) {
                categories.add(categoryName);
            }
            String knowledgePointName = blankToNull(row.get("knowledgePointName"));
            if (categoryName != null && knowledgePointName != null) {
                String key = categoryName + "\n" + knowledgePointName;
                if (seenKp.add(key) && !questionService.knowledgePointExists(
                        bankId, categoryName, knowledgePointName)) {
                    Map<String, String> item = new LinkedHashMap<>();
                    item.put("category", categoryName);
                    item.put("name", knowledgePointName);
                    knowledgePoints.add(item);
                }
            }
        }
        Map<String, Object> pending = new LinkedHashMap<>();
        if (!categories.isEmpty()) {
            pending.put("categories", new ArrayList<>(categories));
        }
        if (!knowledgePoints.isEmpty()) {
            pending.put("knowledgePoints", knowledgePoints);
        }
        return pending;
    }

    private static boolean hasPendingHierarchy(Map<String, Object> pending) {
        if (pending == null || pending.isEmpty()) {
            return false;
        }
        Object categories = pending.get("categories");
        Object knowledgePoints = pending.get("knowledgePoints");
        boolean hasCategories = categories instanceof List<?> list && !list.isEmpty();
        boolean hasKnowledgePoints = knowledgePoints instanceof List<?> list && !list.isEmpty();
        return hasCategories || hasKnowledgePoints;
    }

    private static boolean isHierarchyConfirmed(Map<String, Object> confirm) {
        if (confirm == null || confirm.isEmpty()) {
            return false;
        }
        if (Boolean.TRUE.equals(confirm.get("confirmPendingHierarchy"))) {
            return true;
        }
        Object confirmed = confirm.get("confirmed");
        if (Boolean.TRUE.equals(confirmed) || "true".equalsIgnoreCase(String.valueOf(confirmed))) {
            return true;
        }
        return false;
    }

    private static String blankToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equals(text) ? null : text;
    }

    private static String stringOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static BigDecimal toScore(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
