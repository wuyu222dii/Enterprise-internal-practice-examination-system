package com.examsystem.modules.organization.repository;

import com.examsystem.modules.organization.entity.Employee;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface EmployeeRepository extends JpaRepository<Employee, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Employee> findLockedById(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Employee> findLockedByEmployeeNo(String employeeNo);

    boolean existsByDepartmentId(String departmentId);

    @Modifying
    @Query(value = "UPDATE wrong_book_entries SET updated_at = CURRENT_TIMESTAMP "
            + "WHERE employee_id = :id AND status = 'pending'", nativeQuery = true)
    int restartPendingRetention(@Param("id") String employeeId);

    interface Assignee {
        String getId();
        String getEmployeeNo();
        String getDisplayName();
        String getDepartmentId();
    }

    // Read only the four roster columns, never employee credentials or phone numbers.
    List<Assignee> findByStatusOrderByEmployeeNoAsc(String status);

    @Query("select e.id from Employee e where e.status = 'active' and e.id in :ids")
    java.util.Set<String> activeIds(@Param("ids") List<String> ids);

    Optional<Employee> findByEmployeeNo(String employeeNo);

    Optional<Employee> findByPhoneLookup(String phoneLookup);

    Optional<Employee> findByMiniProgramOpenId(String miniProgramOpenId);

    interface DepartmentCount {
        String getDepartmentId();
        long getTotal();
    }

    @Query("select e.departmentId as departmentId, count(e) as total from Employee e "
            + "where e.status = :status group by e.departmentId")
    List<DepartmentCount> countByDepartment(@Param("status") String status);

    long countByDepartmentIdAndStatus(String departmentId, String status);

    long countByAdminTrueAndHasOutageDispositionTrueAndStatus(String status);

    long countByAdminTrueAndStatus(String status);

    /**
     * {@code keywordPattern} must always be a non-null LIKE pattern ("%" matches everything).
     * PostgreSQL cannot infer the type of a NULL parameter inside a LIKE and rejects the query with
     * "operator does not exist: character varying ~~ bytea", so use
     * {@link #searchEmployees(String, String, String, Pageable)} rather than calling this directly.
     */
    @Query("""
            SELECT e FROM Employee e
            WHERE (:departmentId IS NULL OR e.departmentId = :departmentId)
              AND (:status IS NULL OR e.status = :status)
              AND (e.employeeNo LIKE :keywordPattern OR e.displayName LIKE :keywordPattern)
            ORDER BY e.employeeNo ASC
            """)
    Page<Employee> search(
            @Param("departmentId") String departmentId,
            @Param("status") String status,
            @Param("keywordPattern") String keywordPattern,
            Pageable pageable
    );

    default Page<Employee> searchEmployees(String departmentId, String status, String keyword, Pageable pageable) {
        String keywordPattern = keyword == null || keyword.isBlank() ? "%" : "%" + keyword + "%";
        return search(departmentId, status, keywordPattern, pageable);
    }

    /**
     * Only the two columns batch import needs for duplicate detection, so a 5,000-employee
     * population does not get hydrated into entities.
     */
    interface Identifiers {
        String getEmployeeNo();
        String getPhoneLookup();
    }

    @Query("SELECT e.employeeNo as employeeNo, e.phoneLookup as phoneLookup FROM Employee e")
    List<Identifiers> findAllIdentifiers();
}
