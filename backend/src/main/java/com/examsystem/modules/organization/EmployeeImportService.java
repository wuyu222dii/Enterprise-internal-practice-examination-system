package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.ExcelCellHelper;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.organization.dto.CreateEmployeeRequest;
import com.examsystem.modules.organization.dto.EmployeeImportResponse;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.entity.EmployeeCredentialBatch;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeCredentialBatchRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.SecurityUtils;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class EmployeeImportService {

    private static final String[] HEADERS = {"employeeNo", "displayName", "departmentPath", "phone"};

    private final IdempotencyService idempotency;
    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final DepartmentRepository departmentRepository;
    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public EmployeeImportService(
            IdempotencyService idempotency,
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            DepartmentRepository departmentRepository,
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            PasswordEncoder passwordEncoder,
            AuditService auditService
    ) {
        this.idempotency = idempotency;
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.departmentRepository = departmentRepository;
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    public byte[] downloadTemplate() throws IOException {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("员工");
            sheet.createFreezePane(0, 1);
            Row header = sheet.createRow(0);
            var text = workbook.createCellStyle();
            text.setDataFormat(workbook.createDataFormat().getFormat("@"));
            for (int i = 0; i < HEADERS.length; i++) {
                header.createCell(i).setCellValue(HEADERS[i]);
                sheet.setColumnWidth(i, (i == 2 ? 40 : 20) * 256);
                sheet.setDefaultColumnStyle(i, text);
            }
            workbook.write(out);
            return out.toByteArray();
        }
    }

    public record Preview(int validCount, int skippedCount, List<Map<String, Object>> skippedRows, String previewToken) {}
    private record PendingEmployee(String employeeNo, String displayName, String departmentId, String phone) {}
    private record CheckedImport(List<PendingEmployee> rows, List<Map<String, Object>> skipped) {
        String fingerprint() {
            return digest(JsonHelper.toJson(this).getBytes(StandardCharsets.UTF_8));
        }
    }

    @Transactional
    public Preview preview(MultipartFile file) {
        byte[] bytes = readFile(file);
        CheckedImport checked = validate(bytes);
        String token = UUID.randomUUID().toString();
        // Retain only the decision fingerprint, never the uploaded workbook or its employee data.
        if (!checked.rows.isEmpty()) {
            idempotency.store(token, "employee-preview:" + scope(bytes), checked.fingerprint());
        }
        return new Preview(checked.rows.size(), checked.skipped.size(), checked.skipped, token);
    }

    @Transactional
    public EmployeeImportResponse importEmployees(MultipartFile file, String previewToken) {
        if (previewToken.isBlank() || previewToken.length() > 64) {
            throw BusinessException.of(ErrorCode.IMP_TASK_NOT_CONFIRMED, "请先上传员工表并预览", 409);
        }
        byte[] bytes = readFile(file);
        String scope = scope(bytes);
        departmentRepository.lockOrganization();
        employeeRepository.findById(SecurityUtils.getCurrentEmployeeId())
                .filter(actor -> actor.isAdmin() && "active".equals(actor.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.SEC_FORBIDDEN, "需要有效管理员权限", 403));
        return idempotency.execute(previewToken, "employee-import:" + scope, EmployeeImportResponse.class, () -> {
            String expected = idempotency.find(previewToken, "employee-preview:" + scope, String.class)
                    .orElseThrow(EmployeeImportService::stalePreview);
            CheckedImport checked = validate(bytes);
            if (!expected.equals(checked.fingerprint())) throw stalePreview();
            return createEmployees(checked);
        });
    }

    private static BusinessException stalePreview() {
        return BusinessException.of(ErrorCode.IMP_PREVIEW_STALE, "文件或人员、部门信息已变化，请重新预览", 409);
    }

    private static String scope(byte[] bytes) {
        return SecurityUtils.getCurrentEmployeeId() + ":" + digest(bytes);
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static byte[] readFile(MultipartFile file) {
        if (file.isEmpty() || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx")) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请上传非空 .xlsx 文件", 422);
        }
        try {
            return file.getBytes();
        } catch (IOException ex) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "文件读取失败", 422);
        }
    }

    private CheckedImport validate(byte[] bytes) {
        var departmentsByPath = departmentRepository.activeByPath();
        List<Map<String, Object>> skippedRows = new ArrayList<>();
        List<PendingEmployee> rows = new ArrayList<>();
        Set<String> seenEmployeeNos = new HashSet<>();
        Set<String> seenPhoneIndexes = new HashSet<>();
        for (Object[] identifiers : employeeRepository.findAllIdentifiers()) {
            seenEmployeeNos.add((String) identifiers[0]);
            String phoneIndex = (String) identifiers[1];
            if (phoneIndex != null && !phoneIndex.isBlank()) {
                seenPhoneIndexes.add(phoneIndex);
            }
        }

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (workbook.getNumberOfSheets() != 1 || workbook.isMacroEnabled()
                    || !workbook.getExternalLinksTable().isEmpty()) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅支持单表且无宏或外链的员工模板", 422);
            }
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(0);
            if (headerRow == null || !validateHeaders(headerRow)) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "表头不正确", 422);
            }

            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                if (hasExtraValues(row)) {
                    throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "员工模板只允许填写四列", 422);
                }
                if (isEmptyRow(row)) continue;
                int rowNum = row.getRowNum() + 1;
                String employeeNo = cellValue(row, 0);
                String displayName = cellValue(row, 1);
                String departmentPath = cellValue(row, 2);
                String phone = cellValue(row, 3);

                if (employeeNo.isBlank() || displayName.isBlank() || departmentPath.isBlank() || phone.isBlank()) {
                    skippedRows.add(skipRow(rowNum, "必填字段缺失"));
                    continue;
                }
                if (!phone.matches(CreateEmployeeRequest.PHONE_PATTERN) || employeeNo.length() > 50
                        || displayName.length() > 100) {
                    skippedRows.add(skipRow(rowNum, "手机号格式或工号、姓名长度不正确"));
                    continue;
                }
                departmentPath = DepartmentRepository.normalizePath(departmentPath);
                if (!departmentsByPath.containsKey(departmentPath)) {
                    skippedRows.add(skipRow(rowNum, "ORG_INVALID_DEPARTMENT_PATH"));
                    continue;
                }
                // Accepted rows are added to these sets below, so they also catch duplicates
                // occurring within the uploaded file itself.
                if (seenEmployeeNos.contains(employeeNo)) {
                    skippedRows.add(skipRow(rowNum, "ORG_DUPLICATE_EMPLOYEE_NO"));
                    continue;
                }
                String phoneIndex = fieldCipher.phoneIndex(phone);
                if (seenPhoneIndexes.contains(phoneIndex)) {
                    skippedRows.add(skipRow(rowNum, "ORG_DUPLICATE_PHONE"));
                    continue;
                }

                rows.add(new PendingEmployee(employeeNo, displayName, departmentsByPath.get(departmentPath).getId(), phone));
                seenEmployeeNos.add(employeeNo);
                seenPhoneIndexes.add(phoneIndex);
            }
        } catch (IOException | org.apache.poi.UnsupportedFileFormatException | org.apache.poi.ooxml.POIXMLException e) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "文件解析失败", 422);
        }
        return new CheckedImport(rows, skippedRows);
    }

    private EmployeeImportResponse createEmployees(CheckedImport checked) {
        String importId = IdGenerator.newId("eib");
        List<Map<String, Object>> skippedRows = checked.skipped;
        List<CredentialRow> created = new ArrayList<>();
        List<Employee> newEmployees = new ArrayList<>();
        for (PendingEmployee row : checked.rows) {
            String tempPassword = generateTemporaryPassword();
            Employee employee = new Employee();
            employee.setId(IdGenerator.newId("emp"));
            employee.setEmployeeNo(row.employeeNo);
            employee.setDisplayName(row.displayName);
            employee.setDepartmentId(row.departmentId);
            employee.setPhone(row.phone);
            employee.setPasswordHash(passwordEncoder.encode(tempPassword));
            employee.setStatus("active");
            employee.setAdmin(false);
            employee.setHasOutageDisposition(false);
            employee.setMustChangePassword(true);
            employee.setFailedLoginCount(0);
            newEmployees.add(employee);
            created.add(new CredentialRow(row.employeeNo, row.displayName, tempPassword));
        }
        employeeRepository.saveAllAndFlush(newEmployees);
        auditService.log("employee.import", "EmployeeImport", importId, null,
                Map.of("created", newEmployees.size(), "skipped", skippedRows.size()), "员工批量建档");
        for (Employee employee : newEmployees) {
            auditService.log("employee.create", "Employee", employee.getId(), null,
                    Map.of("departmentId", employee.getDepartmentId(), "batchId", importId), "员工导入");
        }

        String credentialBatchId = null;
        if (!created.isEmpty()) {
            credentialBatchId = saveCredentialBatch(created);
        }

        return new EmployeeImportResponse(
                importId,
                created.size(),
                skippedRows.size(),
                skippedRows,
                credentialBatchId
        );
    }

    private String saveCredentialBatch(List<CredentialRow> rows) {
        String batchId = IdGenerator.newId("ecb");
        String fileKey = "credentials/" + batchId + ".xlsx";
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    fileStore.delete(fileKey);
                }
            }
        });
        fileStore.write(fileKey, out -> {
            try (Workbook workbook = new XSSFWorkbook()) {
                Sheet sheet = workbook.createSheet("credentials");
                Row header = sheet.createRow(0);
                header.createCell(0).setCellValue("employeeNo");
                header.createCell(1).setCellValue("displayName");
                header.createCell(2).setCellValue("temporaryPassword");
                int idx = 1;
                for (CredentialRow row : rows) {
                    Row r = sheet.createRow(idx++);
                    r.createCell(0).setCellValue(ExcelCellHelper.sanitize(row.employeeNo()));
                    r.createCell(1).setCellValue(ExcelCellHelper.sanitize(row.displayName()));
                    r.createCell(2).setCellValue(ExcelCellHelper.sanitize(row.temporaryPassword()));
                }
                workbook.write(out);
            }
        });

        EmployeeCredentialBatch batch = new EmployeeCredentialBatch();
        batch.setId(batchId);
        batch.setCreatedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        batch.setExpiresAt(Instant.now().plus(24, ChronoUnit.HOURS));
        batch.setFileKey(fileKey);
        credentialBatchRepository.save(batch);
        auditService.log("credential.issue", "EmployeeCredentialBatch", batchId, null,
                Map.of("count", rows.size(), "expiresAt", batch.getExpiresAt().toString()), "导入凭据限发起人下载一次");
        return batchId;
    }

    private boolean validateHeaders(Row headerRow) {
        if (hasExtraValues(headerRow)) {
            return false;
        }
        for (int i = 0; i < HEADERS.length; i++) {
            if (!HEADERS[i].equals(cellValue(headerRow, i))) {
                return false;
            }
        }
        return true;
    }

    private boolean hasExtraValues(Row row) {
        // Some Excel editors retain formatting on empty cells beyond the template.
        if (row.getLastCellNum() <= HEADERS.length) return false;
        for (var cell : row) {
            int index = cell.getColumnIndex();
            if (index >= HEADERS.length && !cellValue(row, index).isBlank()) return true;
        }
        return false;
    }

    private boolean isEmptyRow(Row row) {
        for (int i = 0; i < HEADERS.length; i++) {
            if (!cellValue(row, i).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private String cellValue(Row row, int index) {
        if (row.getCell(index) == null) {
            return "";
        }
        var cell = row.getCell(index);
        if (cell.getCellType() == CellType.FORMULA) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "员工表格不得包含公式", 422);
        }
        if (cell.getCellType() == CellType.NUMERIC && index == 3) {
            return java.math.BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
        }
        return new DataFormatter().formatCellValue(cell).trim();
    }

    private Map<String, Object> skipRow(int row, String reason) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("row", row);
        entry.put("reason", reason);
        return entry;
    }

    private String generateTemporaryPassword() {
        // Avoid a leading @ so formula escaping never changes the generated credential.
        String password;
        do {
            password = PasswordPolicy.generateTemporary();
        } while (password.startsWith("@"));
        return password;
    }

    private record CredentialRow(String employeeNo, String displayName, String temporaryPassword) {
    }
}
