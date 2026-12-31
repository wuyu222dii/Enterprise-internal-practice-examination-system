package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.Exam;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ExamRepository extends JpaRepository<Exam, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Exam> findLockedById(String id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select e from Exam e where e.id = (select a.examId from ExamAttempt a where a.id = :attemptId)")
    Optional<Exam> findForReview(@Param("attemptId") String attemptId);

    Page<Exam> findByTitleContainingIgnoreCaseOrExamCodeContainingIgnoreCaseOrderByCreatedAtDescIdAsc(
            String title, String code, Pageable pageable);

    List<Exam> findByMakeupOfAndPublishedVersionIdIsNotNullOrderByCreatedAtAsc(String id);

    List<Exam> findByLifecycleAndRunStatus(String lifecycle, String runStatus);

    List<Exam> findByLifecycle(String lifecycle);

    Optional<Exam> findByExamCode(String examCode);

    boolean existsByExamCode(String examCode);
}
