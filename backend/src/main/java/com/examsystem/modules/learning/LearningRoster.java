package com.examsystem.modules.learning;

import com.examsystem.modules.organization.repository.DepartmentRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

@Repository
class LearningRoster {
    private final JdbcTemplate jdbc;
    private final DepartmentRepository departments;

    LearningRoster(JdbcTemplate jdbc, DepartmentRepository departments) {
        this.jdbc = jdbc;
        this.departments = departments;
    }

    Map<String, String> departmentsByEmployee(YearMonth month) {
        Map<String, String> roster = new HashMap<>();
        jdbc.query("select employee_id, department_path from learning_roster where report_month=?", row -> {
            roster.put(row.getString(1), row.getString(2));
        }, month.toString());
        return roster;
    }

    void captureIfMissing(YearMonth current) {
        String month = current.toString();
        if (hasRoster(month)) {
            return;
        }
        // Serialize competing snapshots with employee transfers and department changes.
        departments.lockOrganization();
        if (!hasRoster(month)) {
            jdbc.update("""
                    insert into learning_roster (report_month, employee_id, department_path)
                    select ?, e.id, d.path from employees e join departments d on d.id=e.department_id
                    where e.status='active' and d.status='active'
                    """, month);
        }
    }

    private boolean hasRoster(String month) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from learning_roster where report_month=?)", Boolean.class, month));
    }
}
