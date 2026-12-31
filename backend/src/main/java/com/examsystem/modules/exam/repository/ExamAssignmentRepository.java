package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.ExamAssignment;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface ExamAssignmentRepository extends JpaRepository<ExamAssignment, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ExamAssignment> findLockedByPublishedVersionIdAndEmployeeId(String publishedVersionId, String employeeId);

    List<ExamAssignment> findByPublishedVersionId(String publishedVersionId);
    Page<ExamAssignment> findByPublishedVersionIdOrderByEmployeeNoSnapshotAsc(String publishedVersionId, Pageable pageable);
    Optional<ExamAssignment> findByPublishedVersionIdAndEmployeeId(String publishedVersionId, String employeeId);
    List<ExamAssignment> findByEmployeeId(String employeeId);
}
