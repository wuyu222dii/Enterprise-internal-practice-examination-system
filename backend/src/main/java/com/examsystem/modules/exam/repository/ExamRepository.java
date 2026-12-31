package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.Exam;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface ExamRepository extends JpaRepository<Exam, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Exam> findLockedById(String id);

    Page<Exam> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<Exam> findByLifecycleAndRunStatus(String lifecycle, String runStatus);

    List<Exam> findByLifecycle(String lifecycle);

    Optional<Exam> findByExamCode(String examCode);

    boolean existsByExamCode(String examCode);
}
