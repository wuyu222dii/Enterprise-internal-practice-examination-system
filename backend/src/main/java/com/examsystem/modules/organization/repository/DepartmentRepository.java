package com.examsystem.modules.organization.repository;

import com.examsystem.modules.organization.entity.Department;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface DepartmentRepository extends JpaRepository<Department, String> {

    // All organization writes lock the same root first, including employee imports and grants.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<Department> findLockedByParentIdIsNullOrderByIdAsc();

    default void lockOrganization() {
        findLockedByParentIdIsNullOrderByIdAsc();
    }

    default java.util.Map<String, Department> activeByPath() {
        var active = new java.util.HashMap<String, Department>();
        var activeIds = new java.util.HashSet<String>();
        for (Department department : findAllByOrderByPathAsc()) {
            if ("active".equals(department.getStatus())
                    && (department.getParentId() == null || activeIds.contains(department.getParentId()))) {
                activeIds.add(department.getId());
                active.put(department.getPath(), department);
            }
        }
        return active;
    }

    static String normalizePath(String path) {
        String trimmed = path.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    List<Department> findAllByOrderByPathAsc();

    Optional<Department> findByParentIdAndName(String parentId, String name);

    boolean existsByParentId(String parentId);
}
