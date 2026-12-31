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

    @Query("""
            SELECT e FROM Employee e WHERE e.status = 'active'
              AND (e.id IN :ids OR e.employeeNo IN :numbers OR e.departmentId IN :departments)
            ORDER BY e.employeeNo
            """)
    List<Employee> findAssignees(@Param("ids") List<String> ids, @Param("numbers") List<String> numbers,
                                 @Param("departments") List<String> departments, Pageable page);

    Optional<Employee> findByEmployeeNo(String employeeNo);

    Optional<Employee> findByPhoneLookup(String phoneLookup);

    Optional<Employee> findByMiniProgramOpenId(String miniProgramOpenId);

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
    @Query("SELECT e.employeeNo, e.phoneLookup FROM Employee e")
    List<Object[]> findAllIdentifiers();
}
