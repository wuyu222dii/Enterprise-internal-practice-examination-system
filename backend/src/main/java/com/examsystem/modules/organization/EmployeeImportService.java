package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.ExcelCellHelper;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.organization.dto.CreateEmployeeRequest;
import com.examsystem.modules.organization.dto.EmployeeImportResponse;
import com.examsystem.modules.organization.entity.Department;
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

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class EmployeeImportService {

    private static final String[] HEADERS = {"employeeNo", "displayName", "departmentPath", "phone"};

    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final DepartmentRepository departmentRepository;
    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public EmployeeImportService(
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            DepartmentRepository departmentRepository,
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            PasswordEncoder passwordEncoder,
            AuditService auditService
    ) {
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.departmentRepository = departmentRepository;
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Transactional
    public EmployeeImportResponse importEmployees(MultipartFile file) {
        if (file.getOriginalFilename() == null || !file.getOriginalFilename().endsWith(".xlsx")) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅支持 .xlsx 文件", 422);
        }

        departmentRepository.lockOrganization();
        Map<String, Department> departmentsByPath = departmentRepository.activeByPath();
        String importId = IdGenerator.newId("eib");

        List<Map<String, Object>> skippedRows = new ArrayList<>();
        List<CredentialRow> created = new ArrayList<>();
        List<Employee> newEmployees = new ArrayList<>();
        Set<String> seenEmployeeNos = new HashSet<>();
        Set<String> seenPhoneIndexes = new HashSet<>();
        for (Object[] identifiers : employeeRepository.findAllIdentifiers()) {
            seenEmployeeNos.add((String) identifiers[0]);
            String phoneIndex = (String) identifiers[1];
            if (phoneIndex != null && !phoneIndex.isBlank()) {
                seenPhoneIndexes.add(phoneIndex);
            }
        }

        try (var input = file.getInputStream(); XSSFWorkbook workbook = new XSSFWorkbook(input)) {
            if (workbook.getNumberOfSheets() != 1 || workbook.isMacroEnabled()
                    || !workbook.getExternalLinksTable().isEmpty()) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅支持单表且无宏或外链的员工模板", 422);
            }
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(0);
            if (headerRow == null || !validateHeaders(headerRow)) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "表头不正确", 422);
            }

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null || isEmptyRow(row)) {
                    continue;
                }
                int rowNum = i + 1;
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

                String tempPassword = generateTemporaryPassword();
                Department department = departmentsByPath.get(departmentPath);
                Employee employee = new Employee();
                employee.setId(IdGenerator.newId("emp"));
                employee.setEmployeeNo(employeeNo);
                employee.setDisplayName(displayName);
                employee.setDepartmentId(department.getId());
                employee.setPhone(phone);
                employee.setPasswordHash(passwordEncoder.encode(tempPassword));
                employee.setStatus("active");
                employee.setAdmin(false);
                employee.setHasOutageDisposition(false);
                employee.setMustChangePassword(true);
                employee.setFailedLoginCount(0);
                newEmployees.add(employee);

                seenEmployeeNos.add(employeeNo);
                seenPhoneIndexes.add(phoneIndex);
                created.add(new CredentialRow(employeeNo, displayName, tempPassword));
            }
        } catch (IOException | org.apache.poi.UnsupportedFileFormatException | org.apache.poi.ooxml.POIXMLException e) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "文件解析失败", 422);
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
        if (headerRow.getLastCellNum() != HEADERS.length) {
            return false;
        }
        for (int i = 0; i < HEADERS.length; i++) {
            if (!HEADERS[i].equals(cellValue(headerRow, i))) {
                return false;
            }
        }
        return true;
    }

    private boolean isEmptyRow(Row row) {
        for (int i = 0; i < 4; i++) {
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
