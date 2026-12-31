package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.ExamAssignment;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface ExamAssignmentRepository extends JpaRepository<ExamAssignment, String> {
    interface ScoreSummary {
        String getEmployeeId();
        int getAttemptCount();
        int getInProgress();
        BigDecimal getBestScore();
    }

    // Aggregate only the fields needed by the dashboard. Answer details stay encrypted in the database.
    @Query("""
            select s.employeeId as employeeId, count(a.id) as attemptCount,
                   max(case when a.voided = false and a.attemptStatus in ('inProgress','submitting')
                            then 1 else 0 end) as inProgress,
                   max(case when a.voided = false and a.attemptStatus = 'completed' and r.officialValid = true
                            then r.totalScore else null end) as bestScore
            from ExamAssignment s
            left join ExamAttempt a on a.employeeId = s.employeeId and a.examId = :examId
            left join ExamResult r on r.examAttemptId = a.id
            where s.publishedVersionId = :versionId
            group by s.employeeId
            """)
    List<ScoreSummary> summarize(@Param("examId") String examId, @Param("versionId") String versionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ExamAssignment> findLockedByPublishedVersionIdAndEmployeeId(String publishedVersionId, String employeeId);

    List<ExamAssignment> findByPublishedVersionId(String publishedVersionId);
    Page<ExamAssignment> findByPublishedVersionIdOrderByEmployeeNoSnapshotAsc(String publishedVersionId, Pageable pageable);
    Optional<ExamAssignment> findByPublishedVersionIdAndEmployeeId(String publishedVersionId, String employeeId);
    List<ExamAssignment> findByEmployeeId(String employeeId);
}
