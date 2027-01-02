package com.examsystem.modules.importjob;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.importjob.dto.ConfirmImportRequest;
import com.examsystem.modules.importjob.entity.ImportTask;
import com.examsystem.modules.importjob.repository.ImportTaskRepository;
import com.examsystem.modules.question.QuestionBankService;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.QuestionVersionService;
import com.examsystem.modules.question.dto.CreateQuestionRequest;
import com.examsystem.modules.question.dto.QuestionVersionInput;
import com.examsystem.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ImportService {

    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final String READY = "preview_ready";
    private static final String NEEDS_REVALIDATION = "needs_revalidation";
    private static final String EXPIRED = "expired";
    private static final String COMPLETED = "completed";
    private static final Set<String> CANCELLABLE = Set.of(READY, NEEDS_REVALIDATION);
    private static final Set<String> REVALIDATABLE = Set.of(READY, NEEDS_REVALIDATION, EXPIRED);

    private final ImportTaskRepository importTaskRepository;
    private final QuestionService questionService;
    private final QuestionBankService banks;
    private final QuestionVersionService versions;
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
            QuestionBankService banks,
            QuestionVersionService versions,
            AuditService auditService,
            FileStore fileStore,
            IdempotencyService idempotency,
            @Value("${exam.retention.import-confirm-days:30}") int confirmDays
    ) {
        this.importTaskRepository = importTaskRepository;
        this.questionService = questionService;
        this.banks = banks;
        this.versions = versions;
        this.auditService = auditService;
        this.fileStore = fileStore;
        this.idempotency = idempotency;
        this.confirmDays = confirmDays;
    }

    public byte[] downloadTemplate(String questionBankId) {
        SecurityUtils.requireAdmin();
        questionService.requireActiveBank(questionBankId);
        return QuestionImportWorkbooks.template();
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
        task.setStatus(READY);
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
        preview.put("confirmToken", READY.equals(task.getStatus()) ? task.getConfirmToken() : null);
        preview.put("importableCount", task.getImportableCount());
        preview.put("errorCount", task.getErrorCount());
        preview.put("totalCount", task.getImportableCount() + task.getErrorCount());
        preview.put("lastActivityAt", task.getLastActivityAt());
        preview.put("previewExpiresAt", task.getLastActivityAt().plus(confirmDays, ChronoUnit.DAYS));
        preview.putIfAbsent("pendingHierarchy", Map.of());
        return preview;
    }

    @Transactional(noRollbackFor = StalePreview.class)
    public Map<String, Object> confirm(String id, ConfirmImportRequest request, String idempotencyKey) {
        SecurityUtils.requireAdmin();
        ImportTask task = getTaskEntity(id);
        String scope = "import:confirm:" + id;
        if (COMPLETED.equals(task.getStatus())) {
            boolean retry = idempotencyKey != null && !idempotencyKey.isBlank()
                    && idempotency.find(idempotencyKey, scope, Object.class).isPresent();
            logTask("import.confirm.repeat", task);
            if (retry) {
                return result(task);
            }
        }
        List<Map<String, Object>> validRows = validatePreview(task, request);
        List<CreateQuestionRequest> requests = buildQuestions(task.getQuestionBankId(), validRows);
        int imported = versions.createQuestions(task.getQuestionBankId(), requests);
        if (imported != task.getImportableCount()) {
            throw new IllegalStateException("导入数量与预览不一致");
        }
        task.setStatus(COMPLETED);
        task.setCompletedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        task.setLastActivityAt(task.getCompletedAt());
        task.setConfirmToken(null);
        importTaskRepository.save(task);
        logTask("import.confirm", task);
        Map<String, Object> result = result(task);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            idempotency.store(idempotencyKey, scope, result);
        }
        return result;
    }

    private List<Map<String, Object>> validatePreview(ImportTask task, ConfirmImportRequest request) {
        expireIfStale(task);
        if (EXPIRED.equals(task.getStatus())) {
            throw new StalePreview("任务已过期，不可确认");
        }
        if (!READY.equals(task.getStatus())) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "任务状态不允许确认", 409);
        }
        if (task.getConfirmToken() == null || !request.confirmToken().equals(task.getConfirmToken())) {
            throw BusinessException.of(ErrorCode.IMP_PREVIEW_STALE, "确认令牌无效或已过期", 409);
        }
        boolean active = "active".equals(banks.lockBank(task.getQuestionBankId()).getStatus());
        Map<String, Object> originalPreview = JsonHelper.toMap(task.getPreviewJson());
        List<Map<String, Object>> originalValid = rows(originalPreview, "validRows");
        Map<String, Object> working = preparePreview(task.getQuestionBankId(), readFile(task));
        Map<String, Object> pending = hierarchy(working);
        if (!active || !originalPreview.containsKey("pendingHierarchy")
                || !QuestionImportDeduper.rowIdentities(originalValid).equals(
                        QuestionImportDeduper.rowIdentities(rows(working, "validRows")))
                || !pending.equals(hierarchy(originalPreview))
                || !rows(originalPreview, "errorRows").equals(rows(working, "errorRows"))) {
            task.setStatus(NEEDS_REVALIDATION);
            task.setConfirmToken(null);
            task.setLastActivityAt(Instant.now());
            logTask("import.confirm.stale", task);
            throw new StalePreview("题库、分类或知识点已变化，请重新校验");
        }
        if (originalValid.isEmpty()) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "没有可导入行", 409);
        }
        if (hasPendingHierarchy(pending) && !request.hierarchyConfirmed()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "存在未知分类或知识点，请确认后再导入", 422);
        }
        return originalValid;
    }

    private List<CreateQuestionRequest> buildQuestions(String bankId, List<Map<String, Object>> originalValid) {
        Map<String, String> categoryIds = new HashMap<>();
        Map<String, String> knowledgePointIds = new HashMap<>();
        List<CreateQuestionRequest> requests = new ArrayList<>(originalValid.size());
        for (Map<String, Object> row : originalValid) {
            String categoryName = blankToNull(row.get("categoryName"));
            String categoryId = categoryIds.computeIfAbsent(categoryName == null ? "导入默认" : categoryName,
                    name -> banks.getOrCreateCategory(bankId, name));
            String knowledgePointName = blankToNull(row.get("knowledgePointName"));
            String knowledgePointId = null;
            if (knowledgePointName != null) {
                String kpKey = categoryId + "\n" + knowledgePointName;
                knowledgePointId = knowledgePointIds.computeIfAbsent(kpKey,
                        ignored -> banks.getOrCreateKnowledgePoint(categoryId, knowledgePointName));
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
        return requests;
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
        if (EXPIRED.equals(task.getStatus())) {
            throw new StalePreview("任务已过期，不可取消");
        }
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
        task.setStatus(READY);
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
        if (task.getFileKey() == null) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "导入文件和错误报告已清理", 404);
        }
        Map<String, Object> preview = JsonHelper.toMap(task.getPreviewJson());
        byte[] report = QuestionImportWorkbooks.errors(rows(preview, "errorRows"));
        task.setLastActivityAt(Instant.now());
        logTask("import.errors.download", task);
        return report;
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
            task.setStatus(EXPIRED);
            task.setConfirmToken(null);
            importTaskRepository.save(task);
        }
    }

    private ImportTask getTaskEntity(String id) {
        return importTaskRepository.findByIdForUpdate(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "导题任务不存在", 404));
    }

    // The audit redactor inspects individual map keys. Keep this projection free of tokens and file keys.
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
        dto.put("importedCount", COMPLETED.equals(task.getStatus()) ? task.getImportableCount() : 0);
        dto.put("completedAt", task.getCompletedAt());
        dto.put("fileAvailable", task.getFileKey() != null);
        dto.put("confirmAllowed", READY.equals(task.getStatus())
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
            if (categoryName != null && seenCategories.add(categoryName) && !banks.categoryExists(bankId, categoryName)) {
                categories.add(categoryName);
            }
            String knowledgePointName = blankToNull(row.get("knowledgePointName"));
            if (categoryName != null && knowledgePointName != null) {
                String key = categoryName + "\n" + knowledgePointName;
                if (seenKp.add(key) && !banks.knowledgePointExists(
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

    private static String blankToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equals(text) ? null : text;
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
