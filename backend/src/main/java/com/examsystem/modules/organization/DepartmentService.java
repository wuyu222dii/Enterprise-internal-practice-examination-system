package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.organization.dto.CreateDepartmentRequest;
import com.examsystem.modules.organization.dto.DepartmentDto;
import com.examsystem.modules.organization.dto.UpdateDepartmentRequest;
import com.examsystem.modules.organization.entity.Department;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
class DepartmentService {

    private final DepartmentRepository departmentRepository;
    private final EmployeeRepository employeeRepository;
    private final AuditService auditService;

    DepartmentService(
            DepartmentRepository departmentRepository,
            EmployeeRepository employeeRepository,
            AuditService auditService
    ) {
        this.departmentRepository = departmentRepository;
        this.employeeRepository = employeeRepository;
        this.auditService = auditService;
    }

    public List<DepartmentDto> listDepartments(String format) {
        List<Department> departments = departmentRepository.findAllByOrderByPathAsc();
        Map<String, Long> employeeCounts = employeeRepository.countByDepartment(OrganizationStatus.ACTIVE).stream()
                .collect(Collectors.toMap(EmployeeRepository.DepartmentCount::getDepartmentId,
                        EmployeeRepository.DepartmentCount::getTotal));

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
        department.setStatus(OrganizationStatus.ACTIVE);
        departmentRepository.save(department);

        auditService.log("department.create", "Department", department.getId(), null,
                departmentState(department), "新增部门");
        long employeeCount = employeeRepository.countByDepartmentIdAndStatus(department.getId(), OrganizationStatus.ACTIVE);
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
            OrganizationStatus.validate(request.status());
            if (OrganizationStatus.DISABLED.equals(request.status())) {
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
        String action = OrganizationStatus.DISABLED.equals(request.status()) ? "department.disable"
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
        if (!OrganizationStatus.ACTIVE.equals(department.getStatus())) {
            throw BusinessException.of(ErrorCode.ORG_INVALID_DEPARTMENT_PATH, "上级部门已停用", 422);
        }
    }

    private Map<String, String> departmentState(Department department) {
        return Map.of("path", department.getPath(), "status", department.getStatus());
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
}
