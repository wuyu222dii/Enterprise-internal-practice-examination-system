package com.examsystem.modules.exam;

import com.examsystem.modules.organization.entity.Department;
import com.examsystem.modules.organization.repository.EmployeeRepository;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

record ExamRoster(List<Member> members, Set<String> invalid, Set<String> duplicate) {
    record Member(String employeeId, String employeeNo, String displayName, String departmentPath) {}

    static ExamRoster expand(List<Department> departments, List<EmployeeRepository.Assignee> staff,
                             boolean all, List<String> ids, List<String> numbers, List<String> selectedDepartments) {
        Map<String, Department> active = departments.stream().filter(d -> "active".equals(d.getStatus()))
                .collect(Collectors.toMap(Department::getId, d -> d));
        Set<String> invalid = new LinkedHashSet<>();
        for (String id : selectedDepartments) {
            if (!active.containsKey(id)) invalid.add("不可用部门 " + id);
        }
        Map<String, Long> branches = counts(selectedDepartments);
        var byId = counts(ids);
        var byNo = counts(numbers);
        var members = new ArrayList<Member>();
        Set<String> duplicate = new LinkedHashSet<>();
        for (var employee : staff) {
            Department department = active.get(employee.getDepartmentId());
            if (department == null) continue;
            long matches = (all ? 1 : 0) + byId.getOrDefault(employee.getId(), 0L)
                    + byNo.getOrDefault(employee.getEmployeeNo(), 0L);
            byId.remove(employee.getId());
            byNo.remove(employee.getEmployeeNo());
            int depth = 0;
            for (Department d = department; d != null && depth++ < active.size(); d = active.get(d.getParentId())) {
                matches += branches.getOrDefault(d.getId(), 0L);
            }
            if (matches > 1) duplicate.add(employee.getEmployeeNo());
            if (matches > 0) members.add(new Member(employee.getId(), employee.getEmployeeNo(),
                    employee.getDisplayName(), department.getPath()));
        }
        invalid.addAll(byNo.keySet());
        invalid.addAll(byId.keySet());
        return new ExamRoster(members, invalid, duplicate);
    }

    private static Map<String, Long> counts(List<String> values) {
        return values.stream().collect(Collectors.groupingBy(String::strip, Collectors.counting()));
    }
}
