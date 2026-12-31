package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.ExamPaperItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ExamPaperItemRepository extends JpaRepository<ExamPaperItem, String> {
    @Query("""
            select distinct p.questionVersionId from ExamPaperItem p
            join ExamAttempt a on p.examAttemptId = a.id
            where a.examId = :id and (a.reviewDisclosedAt is not null or
                (:open = true and a.attemptStatus = 'completed' and a.voided = false
                 and exists (select 1 from ExamResult r where r.examAttemptId = a.id and r.officialValid = true)))
            """)
    List<String> disclosedVersions(@Param("id") String id, @Param("open") boolean open);

    interface Candidate {
        String getId();
        String getQuestionId();
        String getType();
        String getStem();
        String getOptionsJson();
    }

    // Reuse checks must not fetch or decrypt the answer/explanation of every candidate.
    @Query("""
            select v.id as id, v.questionId as questionId, v.type as type,
                   v.stem as stem, v.optionsJson as optionsJson
            from QuestionVersion v where v.id in :ids
            """)
    List<Candidate> candidates(@Param("ids") List<String> ids);

    boolean existsByIdAndExamAttemptId(String id, String examAttemptId);
    List<ExamPaperItem> findByExamAttemptIdOrderByItemOrderAsc(String examAttemptId);
}
