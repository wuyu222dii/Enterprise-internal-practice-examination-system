package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.SessionService;
import com.examsystem.modules.organization.dto.AdminGrantsRequest;
import com.examsystem.modules.organization.dto.AssistUnbindRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeResponse;
import com.examsystem.modules.organization.dto.EmployeeSummaryDto;
import com.examsystem.modules.organization.dto.PagedEmployeesDto;
import com.examsystem.modules.organization.dto.ResetPasswordResponse;
import com.examsystem.modules.organization.dto.UpdateEmployeeRequest;
import com.examsystem.modules.organization.entity.Department;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
class EmployeeService {

    private final DepartmentRepository departmentRepository;
    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessionService;
    private final AuditService auditService;

    EmployeeService(
            DepartmentRepository departmentRepository,
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            PasswordEncoder passwordEncoder,
            SessionService sessionService,
            AuditService auditService
    ) {
        this.departmentRepository = departmentRepository;
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.passwordEncoder = passwordEncoder;
        this.sessionService = sessionService;
        this.auditService = auditService;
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
        String temporaryPassword = PasswordPolicy.generateTemporary();

        Employee employee = Employee.onboard(request.employeeNo(), request.displayName(), department.getId(),
                request.phone(), passwordEncoder.encode(temporaryPassword));
        employeeRepository.save(employee);

        auditService.log("employee.create", "Employee", employee.getId(), null,
                employeeState(employee), "手工建档");
        auditService.log("credential.issue", "Employee", employee.getId(), null,
                Map.of("temporary", true), "首次登录需改密");

        EmployeeSummaryDto summary = toEmployeeSummary(employee, Map.of(department.getId(), department.getPath()));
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
        boolean disabling = OrganizationStatus.DISABLED.equals(request.status())
                && OrganizationStatus.ACTIVE.equals(employee.getStatus());
        if (request.status() != null) {
            OrganizationStatus.validate(request.status());
            if (disabling) {
                protectGrants(employee, false, false);
            }
            employee.setStatus(request.status());
        }
        updateProfile(employee, request);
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

    private void updateProfile(Employee employee, UpdateEmployeeRequest request) {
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
                    .filter(existing -> !existing.getId().equals(employee.getId()))
                    .ifPresent(existing -> {
                        throw BusinessException.of(ErrorCode.ORG_DUPLICATE_PHONE, "手机号已存在", 422);
                    });
            employee.setPhone(phone);
        }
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
        if (employee.getWechatRevision() != request.wechatRevision() || !employee.hasWechatBinding()) {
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
        String temporaryPassword = PasswordPolicy.generateTemporary();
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
        if (!OrganizationStatus.ACTIVE.equals(employee.getStatus()) || (newOutage && !newAdmin)) {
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
                .filter(actor -> actor.isAdmin() && OrganizationStatus.ACTIVE.equals(actor.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.SEC_FORBIDDEN, "需要有效管理员权限", 403));
    }

    private void protectGrants(Employee employee, boolean admin, boolean outage) {
        Employee actor = currentAdmin();
        if (employee.isHasOutageDisposition() != outage && !actor.isHasOutageDisposition()) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "只有具备异常处置权限的有效管理员可变更该权限", 403);
        }
        if (employee.isAdmin() && !admin && employeeRepository.countByAdminTrueAndStatus(OrganizationStatus.ACTIVE) <= 1) {
            throw BusinessException.of(ErrorCode.ORG_LAST_ADMIN, "请先将管理员资格转授给其他有效员工", 422);
        }
        if (employee.isAdmin() && employee.isHasOutageDisposition() && !outage
                && employeeRepository.countByAdminTrueAndHasOutageDispositionTrueAndStatus(OrganizationStatus.ACTIVE) <= 1) {
            throw BusinessException.of(ErrorCode.ORG_LAST_OUTAGE_ADMIN, "请先将异常处置权限转授给其他有效管理员", 422);
        }
    }

    private EmployeeSummaryDto toEmployeeSummary(Employee employee, Map<String, String> departmentPaths) {
        return new EmployeeSummaryDto(
                employee.getId(),
                employee.getEmployeeNo(),
                employee.getDisplayName(),
                departmentPaths.getOrDefault(employee.getDepartmentId(), ""),
                employee.maskedPhone(),
                employee.getStatus(),
                employee.isAdmin(),
                employee.isHasOutageDisposition(),
                employee.hasWechatBinding(),
                employee.getWechatRevision()
        );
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

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
