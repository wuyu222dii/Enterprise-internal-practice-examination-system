package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.SessionService;
import com.examsystem.modules.organization.dto.AdminGrantsRequest;
import com.examsystem.modules.organization.dto.AssistUnbindRequest;
import com.examsystem.modules.organization.dto.CreateDepartmentRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeResponse;
import com.examsystem.modules.organization.dto.DepartmentDto;
import com.examsystem.modules.organization.dto.EmployeeSummaryDto;
import com.examsystem.modules.organization.dto.PagedEmployeesDto;
import com.examsystem.modules.organization.dto.ResetPasswordResponse;
import com.examsystem.modules.organization.dto.UpdateDepartmentRequest;
import com.examsystem.modules.organization.dto.UpdateEmployeeRequest;
import com.examsystem.modules.organization.entity.Department;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.entity.EmployeeCredentialBatch;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeCredentialBatchRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.SecurityUtils;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class OrganizationService {

    private final DepartmentRepository departmentRepository;
    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessionService;
    private final AuditService auditService;

    public OrganizationService(
            DepartmentRepository departmentRepository,
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            PasswordEncoder passwordEncoder,
            SessionService sessionService,
            AuditService auditService
    ) {
        this.departmentRepository = departmentRepository;
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.passwordEncoder = passwordEncoder;
        this.sessionService = sessionService;
        this.auditService = auditService;
    }

    public List<DepartmentDto> listDepartments(String format) {
        List<Department> departments = departmentRepository.findAllByOrderByPathAsc();
        Map<String, Long> employeeCounts = departments.stream()
                .collect(Collectors.toMap(
                        Department::getId,
                        dept -> employeeRepository.countByDepartmentIdAndStatus(dept.getId(), "active")
                ));

        if ("flat".equalsIgnoreCase(format)) {
            return departments.stream()
                    .map(dept -> toDepartmentDto(dept, employeeCounts.getOrDefault(dept.getId(), 0L), null))
                    .toList();
        }
        return buildDepartmentTree(departments, employeeCounts);
    }

    @Transactional
    public DepartmentDto createDepartment(CreateDepartmentRequest request) {
        departmentRepository.lockOrganization();
        String name = checkedName(request.name());
        Department parent = departmentRepository.findById(request.parentId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "父部门不存在", 404));

        ensureActive(parent);
        departmentRepository.findByParentIdAndName(request.parentId(), name)
                .ifPresent(existing -> {
                    throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_NAME_DUPLICATE, "同级部门名称重复", 422);
                });

        Department department = new Department();
        department.setId(IdGenerator.newId("dept"));
        department.setName(name);
        department.setParentId(request.parentId());
        department.setPath(parent.getPath() + "/" + name);
        department.setStatus("active");
        departmentRepository.save(department);

        auditService.log("department.create", "Department", department.getId(), null,
                departmentState(department), "新增部门");
        long employeeCount = employeeRepository.countByDepartmentIdAndStatus(department.getId(), "active");
        return toDepartmentDto(department, employeeCount, Collections.emptyList());
    }

    @Transactional
    public void updateDepartment(String id, UpdateDepartmentRequest request) {
        departmentRepository.lockOrganization();
        Department department = departmentRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "部门不存在", 404));
        var before = departmentState(department);
        String name = request.name() == null ? department.getName() : checkedName(request.name());
        String parentId = request.parentId() == null ? department.getParentId() : request.parentId();
        departmentRepository.findByParentIdAndName(parentId, name)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_NAME_DUPLICATE, "同级部门名称重复", 422);
                });
        department.setName(name);
        boolean moved = !Objects.equals(parentId, department.getParentId());
        if (moved) {
            moveDepartment(department, parentId);
        } else if (request.name() != null) {
            updateDepartmentPath(department);
        }

        if (request.status() != null) {
            validateStatus(request.status());
            if ("disabled".equals(request.status())) {
                if (departmentRepository.existsByParentId(id)) {
                    throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_HAS_CHILDREN, "存在下级部门，无法停用", 422);
                }
                if (employeeRepository.existsByDepartmentId(id)) {
                    throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_HAS_EMPLOYEES, "部门内仍有员工，无法停用", 422);
                }
            }
            department.setStatus(request.status());
        }
        departmentRepository.save(department);
        String action = "disabled".equals(request.status()) ? "department.disable"
                : moved ? "department.move" : "department.update";
        auditService.log(action, "Department", id, before, departmentState(department), "调整部门信息");
    }

    private String checkedName(String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.contains("/") || trimmed.length() > 100) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "部门名称必须为 1 至 100 个字符且不能包含 /", 422);
        }
        return trimmed;
    }

    private void ensureActive(Department department) {
        if (!"active".equals(department.getStatus())) {
            throw BusinessException.of(ErrorCode.ORG_INVALID_DEPARTMENT_PATH, "上级部门已停用", 422);
        }
    }

    private Map<String, String> departmentState(Department department) {
        return Map.of("path", department.getPath(), "status", department.getStatus());
    }

    private void validateStatus(String status) {
        if (!"active".equals(status) && !"disabled".equals(status)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "状态无效", 422);
        }
    }

    public PagedEmployeesDto listEmployees(String departmentId, String status, String keyword, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safePageSize = Math.min(Math.max(pageSize, 1), 100);
        Pageable pageable = PageRequest.of(safePage - 1, safePageSize);
        Page<Employee> result = employeeRepository.searchEmployees(
                blankToNull(departmentId),
                blankToNull(status),
                blankToNull(keyword),
                pageable
        );
        Map<String, String> departmentPaths = loadDepartmentPaths();
        List<EmployeeSummaryDto> items = result.getContent().stream()
                .map(employee -> toEmployeeSummary(employee, departmentPaths))
                .toList();
        return new PagedEmployeesDto(items, result.getTotalElements(), safePage, safePageSize);
    }

    @Transactional
    public CreateEmployeeResponse createEmployee(CreateEmployeeRequest request) {
        departmentRepository.lockOrganization();
        if (employeeRepository.findByEmployeeNo(request.employeeNo()).isPresent()) {
            throw BusinessException.of(ErrorCode.ORG_DUPLICATE_EMPLOYEE_NO, "工号已存在", 422);
        }
        if (employeeRepository.findByPhoneLookup(fieldCipher.phoneIndex(request.phone())).isPresent()) {
            throw BusinessException.of(ErrorCode.ORG_DUPLICATE_PHONE, "手机号已存在", 422);
        }

        Department department = resolveDepartmentByPath(request.departmentPath());
        String temporaryPassword = generateTemporaryPassword();

        Employee employee = new Employee();
        employee.setId(IdGenerator.newId("emp"));
        employee.setEmployeeNo(request.employeeNo());
        employee.setDisplayName(request.displayName());
        employee.setDepartmentId(department.getId());
        employee.setPhone(request.phone());
        employee.setPasswordHash(passwordEncoder.encode(temporaryPassword));
        employee.setStatus("active");
        employee.setAdmin(false);
        employee.setHasOutageDisposition(false);
        employee.setMustChangePassword(true);
        employee.setFailedLoginCount(0);
        employeeRepository.save(employee);

        auditService.log("employee.create", "Employee", employee.getId(), null,
                employeeState(employee), "手工建档");
        auditService.log("credential.issue", "Employee", employee.getId(), null,
                Map.of("temporary", true), "首次登录需改密");

        Map<String, String> departmentPaths = loadDepartmentPaths();
        EmployeeSummaryDto summary = toEmployeeSummary(employee, departmentPaths);
        return new CreateEmployeeResponse(summary, temporaryPassword, null);
    }

    public EmployeeSummaryDto getEmployee(String id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "员工不存在", 404));
        return toEmployeeSummary(employee, loadDepartmentPaths());
    }

    @Transactional
    public void updateEmployee(String id, UpdateEmployeeRequest request) {
        departmentRepository.lockOrganization();
        Employee employee = lockedEmployee(id);
        if (request.phone() != null || (request.status() != null && !request.status().equals(employee.getStatus()))) {
            protectRecovery(employee);
        } else {
            currentAdmin();
        }
        var before = employeeState(employee);
        boolean disabling = "disabled".equals(request.status()) && "active".equals(employee.getStatus());
        if (request.status() != null) {
            validateStatus(request.status());
            if (disabling) {
                protectGrants(employee, false, false);
            }
            employee.setStatus(request.status());
        }
        if (request.displayName() != null) {
            if (request.displayName().isBlank() || request.displayName().trim().length() > 100) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "姓名长度必须为 1 至 100 个字符", 422);
            }
            employee.setDisplayName(request.displayName().trim());
        }
        if (request.departmentPath() != null) {
            employee.setDepartmentId(resolveDepartmentByPath(request.departmentPath()).getId());
        }
        if (request.phone() != null) {
            String phone = request.phone().trim();
            if (!phone.matches(CreateEmployeeRequest.PHONE_PATTERN)) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请填写 11 位手机号", 422);
            }
            employeeRepository.findByPhoneLookup(fieldCipher.phoneIndex(phone))
                    .filter(existing -> !existing.getId().equals(id))
                    .ifPresent(existing -> {
                        throw BusinessException.of(ErrorCode.ORG_DUPLICATE_PHONE, "手机号已存在", 422);
                    });
            employee.setPhone(phone);
        }
        employeeRepository.save(employee);
        if (disabling) {
            employeeRepository.restartPendingRetention(id);
            sessionService.invalidateAllSessions(id);
        }
        String action = disabling ? "employee.disable" : request.departmentPath() != null
                ? "employee.move" : "employee.update";
        auditService.log(action, "Employee", id, before, employeeState(employee),
                disabling ? "停用并撤销会话" : "更新员工档案");
    }

    private Map<String, Object> employeeState(Employee employee) {
        return Map.of("displayName", employee.getDisplayName(), "departmentId", employee.getDepartmentId(),
                "status", employee.getStatus(), "phone", Objects.toString(employee.getPhone(), ""));
    }

    private Employee lockedEmployee(String id) {
        return employeeRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "员工不存在", 404));
    }

    @Transactional
    public void assistUnbind(String id, AssistUnbindRequest request) {
        departmentRepository.lockOrganization();
        Employee employee = lockedEmployee(id);
        protectRecovery(employee);
        if (id.equals(SecurityUtils.getCurrentEmployeeId())) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "请在小程序通过短信验证解绑本人微信", 403);
        }
        if (employee.getWechatRevision() != request.wechatRevision() || !isBound(employee)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "微信绑定已变化，请刷新后重新核对", 409);
        }
        employee.setMiniProgramOpenId(null);
        sessionService.invalidateAllSessions(id);
        auditService.log("miniProgram.unbind", "Employee", id, Map.of("miniProgramBound", true),
                Map.of("miniProgramBound", false, "sessionsRevoked", true), "管理员协助解绑：" + request.reason().strip());
    }

    @Transactional
    public ResetPasswordResponse resetEmployeePassword(String id) {
        departmentRepository.lockOrganization();
        Employee employee = lockedEmployee(id);
        protectRecovery(employee);
        String temporaryPassword = generateTemporaryPassword();
        employee.setPasswordHash(passwordEncoder.encode(temporaryPassword));
        employee.setMustChangePassword(true);
        employee.clearLoginFailures();
        employeeRepository.save(employee);
        sessionService.invalidateAllSessions(id);
        auditService.log("password.reset", "Employee", id, null,
                Map.of("temporary", true, "sessionsRevoked", true), "管理员重置");
        auditService.log("credential.issue", "Employee", id, null,
                Map.of("temporary", true), "重置后需改密");
        return new ResetPasswordResponse(temporaryPassword);
    }

    @Transactional
    public void updateAdminGrants(String id, AdminGrantsRequest request) {
        departmentRepository.lockOrganization();
        Employee employee = lockedEmployee(id);
        boolean newAdmin = request.isAdmin() != null ? request.isAdmin() : employee.isAdmin();
        boolean newOutage = request.hasOutageDisposition() != null
                ? request.hasOutageDisposition() : newAdmin && employee.isHasOutageDisposition();
        if (!"active".equals(employee.getStatus()) || (newOutage && !newAdmin)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "仅有效员工可以授权，异常处置须同时具有管理员资格", 422);
        }
        protectGrants(employee, newAdmin, newOutage);
        var before = Map.of("isAdmin", employee.isAdmin(), "hasOutageDisposition", employee.isHasOutageDisposition());
        if ((employee.isAdmin() && !newAdmin) || (employee.isHasOutageDisposition() && !newOutage)) {
            sessionService.invalidateAdminSessions(id);
        }
        employee.setAdmin(newAdmin);
        employee.setHasOutageDisposition(newOutage);
        employeeRepository.save(employee);
        auditService.log("adminGrants.update", "Employee", id, before,
                Map.of("isAdmin", newAdmin, "hasOutageDisposition", newOutage), request.reason());
    }

    private void protectRecovery(Employee employee) {
        // Resetting a privileged account or changing its archive phone must not bypass grant controls.
        Employee actor = currentAdmin();
        if (employee.isHasOutageDisposition() && !actor.isHasOutageDisposition()) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "需具备异常处置权限才能修改该管理员的登录与恢复方式", 403);
        }
    }

    private Employee currentAdmin() {
        // Recheck after acquiring the organization lock in case the caller lost a grant while queued.
        return employeeRepository.findById(SecurityUtils.requirePrincipal().getEmployeeId())
                .filter(actor -> actor.isAdmin() && "active".equals(actor.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.SEC_FORBIDDEN, "需要有效管理员权限", 403));
    }

    private void protectGrants(Employee employee, boolean admin, boolean outage) {
        Employee actor = currentAdmin();
        if (employee.isHasOutageDisposition() != outage && !actor.isHasOutageDisposition()) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "只有具备异常处置权限的有效管理员可变更该权限", 403);
        }
        if (employee.isAdmin() && !admin && employeeRepository.countByAdminTrueAndStatus("active") <= 1) {
            throw BusinessException.of(ErrorCode.ORG_LAST_ADMIN, "请先将管理员资格转授给其他有效员工", 422);
        }
        if (employee.isAdmin() && employee.isHasOutageDisposition() && !outage
                && employeeRepository.countByAdminTrueAndHasOutageDispositionTrueAndStatus("active") <= 1) {
            throw BusinessException.of(ErrorCode.ORG_LAST_OUTAGE_ADMIN, "请先将异常处置权限转授给其他有效管理员", 422);
        }
    }

    @Transactional(rollbackFor = IOException.class, noRollbackFor = BusinessException.class)
    public void downloadCredentialBatch(String batchId, HttpServletResponse response) throws IOException {
        EmployeeCredentialBatch batch = credentialBatchRepository.findLockedById(batchId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "凭据批次不存在", 404));
        if (!batch.getCreatedBy().equals(SecurityUtils.requirePrincipal().getEmployeeId())) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "无权下载该凭据批次", 403);
        }
        if (batch.getDownloadedAt() != null) {
            throw BusinessException.of(ErrorCode.ORG_CREDENTIAL_ALREADY_DOWNLOADED, "凭据已下载过", 410);
        }
        if (!batch.getExpiresAt().isAfter(Instant.now())) {
            if (batch.getFileKey() != null) {
                removeCredentialFile(batch);
                auditService.log("credential.expire", "EmployeeCredentialBatch", batchId, null,
                        Map.of("expired", true, "removed", batch.getFileKey() == null), "凭据已过期");
            }
            throw BusinessException.of(ErrorCode.ORG_CREDENTIAL_BATCH_EXPIRED, "凭据批次已过期", 410);
        }
        Resource content = fileStore.read(batch.getFileKey())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "凭据文件不存在", 404));
        // Keep the batch locked until the complete response is written. An I/O error allows retry.
        byte[] bytes = content.getContentAsByteArray();
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Disposition", "attachment; filename=\"credentials-" + batchId + ".xlsx\"");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
        batch.setDownloadedAt(Instant.now());
        removeCredentialFile(batch);
        auditService.log("credential.download", "EmployeeCredentialBatch", batchId,
                Map.of("downloaded", false), Map.of("downloaded", true), "首次下载完成");
    }

    private void removeCredentialFile(EmployeeCredentialBatch batch) {
        if (batch.getFileKey() != null) {
            try {
                fileStore.delete(batch.getFileKey());
                batch.setFileKey(null);
            } catch (RuntimeException ex) {
                // Keep the file key for retention retries. Expiry/downloadedAt blocks any later access.
                auditService.log("credential.cleanupPending", "EmployeeCredentialBatch", batch.getId(),
                        null, Map.of("retry", true), "清理失败，待定时重试");
            }
        }
    }

    private void moveDepartment(Department department, String newParentId) {
        if (department.getId().equals(newParentId)) {
            throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_CYCLE, "不能将部门移动到自身", 422);
        }
        Department newParent = departmentRepository.findById(newParentId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "目标父部门不存在", 404));
        ensureActive(newParent);
        if (newParent.getPath().startsWith(department.getPath() + "/")
                || newParent.getPath().equals(department.getPath())) {
            throw BusinessException.of(ErrorCode.ORG_DEPARTMENT_CYCLE, "不能将部门移动到其子部门下", 422);
        }

        String oldPathPrefix = department.getPath();
        department.setParentId(newParentId);
        department.setPath(newParent.getPath() + "/" + department.getName());
        departmentRepository.save(department);
        updateDescendantPaths(department, oldPathPrefix);
    }

    private void updateDepartmentPath(Department department) {
        String oldPathPrefix = department.getPath();
        if (department.getParentId() == null) {
            department.setPath("/" + department.getName());
        } else {
            Department parent = departmentRepository.findById(department.getParentId())
                    .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "父部门不存在", 404));
            department.setPath(parent.getPath() + "/" + department.getName());
        }
        departmentRepository.save(department);
        updateDescendantPaths(department, oldPathPrefix);
    }

    private void updateDescendantPaths(Department department, String oldPathPrefix) {
        List<Department> updated = new ArrayList<>();
        for (Department descendant : departmentRepository.findAllByOrderByPathAsc()) {
            if (descendant.getPath().startsWith(oldPathPrefix + "/")) {
                descendant.setPath(department.getPath() + descendant.getPath().substring(oldPathPrefix.length()));
                updated.add(descendant);
            }
        }
        departmentRepository.saveAll(updated);
    }

    private List<DepartmentDto> buildDepartmentTree(List<Department> departments, Map<String, Long> employeeCounts) {
        Map<String, List<Department>> childrenByParent = departments.stream()
                .filter(department -> department.getParentId() != null)
                .collect(Collectors.groupingBy(Department::getParentId));

        return departments.stream()
                .filter(department -> department.getParentId() == null)
                .map(department -> toDepartmentDtoRecursive(department, childrenByParent, employeeCounts))
                .toList();
    }

    private DepartmentDto toDepartmentDtoRecursive(
            Department department,
            Map<String, List<Department>> childrenByParent,
            Map<String, Long> employeeCounts
    ) {
        List<DepartmentDto> children = childrenByParent.getOrDefault(department.getId(), List.of()).stream()
                .map(child -> toDepartmentDtoRecursive(child, childrenByParent, employeeCounts))
                .toList();
        return toDepartmentDto(department, employeeCounts.getOrDefault(department.getId(), 0L), children);
    }

    private DepartmentDto toDepartmentDto(Department department, long employeeCount, List<DepartmentDto> children) {
        return new DepartmentDto(
                department.getId(),
                department.getName(),
                department.getParentId(),
                department.getPath(),
                department.getStatus(),
                employeeCount,
                children != null ? children : Collections.emptyList()
        );
    }

    private EmployeeSummaryDto toEmployeeSummary(Employee employee, Map<String, String> departmentPaths) {
        return new EmployeeSummaryDto(
                employee.getId(),
                employee.getEmployeeNo(),
                employee.getDisplayName(),
                departmentPaths.getOrDefault(employee.getDepartmentId(), ""),
                maskPhone(employee.getPhone()),
                employee.getStatus(),
                employee.isAdmin(),
                employee.isHasOutageDisposition(),
                isBound(employee),
                employee.getWechatRevision()
        );
    }

    private static boolean isBound(Employee employee) {
        return employee.getMiniProgramOpenId() != null && !employee.getMiniProgramOpenId().isBlank();
    }

    private Department resolveDepartmentByPath(String departmentPath) {
        Department department = departmentRepository.activeByPath()
                .get(DepartmentRepository.normalizePath(departmentPath));
        if (department == null) {
            throw BusinessException.of(ErrorCode.ORG_INVALID_DEPARTMENT_PATH, "部门路径无效或部门已停用", 422);
        }
        return department;
    }

    private Map<String, String> loadDepartmentPaths() {
        return departmentRepository.findAllByOrderByPathAsc().stream()
                .collect(Collectors.toMap(Department::getId, Department::getPath));
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return null;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String generateTemporaryPassword() {
        return PasswordPolicy.generateTemporary();
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
