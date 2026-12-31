package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.ExamAttempt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ExamAttemptRepository extends JpaRepository<ExamAttempt, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ExamAttempt> findLockedById(String id);

    List<ExamAttempt> findByExamIdAndEmployeeIdInOrderByAttemptNumberAsc(String examId, List<String> employeeIds);

    Page<ExamAttempt> findByExamIdAndEmployeeIdOrderByAttemptNumberAsc(String examId, String employeeId, Pageable pageable);

    Optional<ExamAttempt> findByExamIdAndEmployeeIdAndAttemptStatusIn(
            String examId, String employeeId, List<String> statuses);

    List<ExamAttempt> findByExamId(String examId);

    @Query("""
            select a.id from ExamAttempt a where a.examId = :exam and a.voided = false
              and a.attemptStatus in ('inProgress','submitting','completed') and
              (not exists (select 1 from ExamPaperItem p where p.examAttemptId = a.id)
               or (:expected > 0 and (select count(p.id) from ExamPaperItem p where p.examAttemptId = a.id) <> :expected)
               or (a.attemptStatus = 'completed' and not exists
                   (select 1 from ExamResult r where r.examAttemptId = a.id and r.officialValid = true))
               or (a.attemptStatus = 'inProgress' and exists
                   (select 1 from ExamResult r where r.examAttemptId = a.id))
               or (a.attemptStatus in ('inProgress','submitting') and exists
                   (select 1 from ExamAttempt other where other.examId = a.examId and other.employeeId = a.employeeId
                    and other.id <> a.id and other.voided = false and other.attemptStatus in ('inProgress','submitting'))))
            """)
    List<String> inconsistentIds(@Param("exam") String exam, @Param("expected") int expected);

    @Query("""
            select a.id from ExamAttempt a where a.examId = :exam and
            (a.attentionFlag = true or (a.voided = false and
               ((a.attemptStatus = 'submitting' and coalesce(a.submittedAt, a.updatedAt) <= :cutoff)
                or (a.attemptStatus = 'inProgress' and a.expiresAt <= :cutoff))))
            """)
    List<String> attentionIds(@Param("exam") String exam, @Param("cutoff") Instant cutoff);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<ExamAttempt> findLockedByExamIdAndAttentionFlagTrueOrderByIdAsc(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<ExamAttempt> findLockedByIdInOrderByIdAsc(java.util.Collection<String> ids);

    boolean existsByExamIdAndReviewDisclosedAtIsNotNull(String examId);

    @Modifying
    @Query("UPDATE ExamAttempt a SET a.reviewDisclosedAt = :now WHERE a.id = :id AND a.reviewDisclosedAt IS NULL")
    int markReviewDisclosed(@Param("id") String id, @Param("now") Instant now);

    List<ExamAttempt> findByAttemptStatusAndExpiresAtBefore(String status, Instant expiresAt);

    @Query("""
            SELECT a.id FROM ExamAttempt a
            WHERE a.attemptStatus = :status AND a.expiresAt < :expiresAt
              AND NOT EXISTS (
                  SELECT 1 FROM Exam e WHERE e.id = a.examId AND e.runStatus = 'paused'
              )
            """)
    List<String> findExpiredIdsExcludingPausedExams(
            @Param("status") String status, @Param("expiresAt") Instant expiresAt);

    Page<ExamAttempt> findByExamIdAndAttemptStatus(String examId, String attemptStatus, Pageable pageable);

    long countByExamIdAndAttemptStatus(String examId, String attemptStatus);

    Page<ExamAttempt> findByEmployeeIdOrderByCreatedAtDesc(String employeeId, Pageable pageable);

    Page<ExamAttempt> findByExamIdOrderByEmployeeIdAscAttemptNumberAsc(String examId, Pageable pageable);
}
