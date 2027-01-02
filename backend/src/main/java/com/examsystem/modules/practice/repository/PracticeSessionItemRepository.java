package com.examsystem.modules.practice.repository;

import com.examsystem.modules.practice.entity.PracticeSessionItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface PracticeSessionItemRepository extends JpaRepository<PracticeSessionItem, String> {
    interface Candidate {
        Instant getCreatedAt();
        String getBankId();
        String getQuestionId();
        String getVersionId();
        String getCategoryId();
        String getKnowledgePointId();
    }

    @Query("""
            select q.createdAt as createdAt, q.questionBankId as bankId, q.id as questionId, v.id as versionId,
                   q.categoryId as categoryId, q.knowledgePointId as knowledgePointId
            from Question q join QuestionBank b on q.questionBankId = b.id
            join QuestionVersion v on q.id = v.questionId
            where (:bank is null or b.id = :bank) and b.status = 'active' and b.practiceEnabled = true
              and q.status = 'active' and v.status = 'active'
              and v.versionNo = (select max(x.versionNo) from QuestionVersion x where x.questionId = q.id)
            order by q.createdAt, q.id
            """)
    List<Candidate> candidates(@Param("bank") String bankId);

    boolean existsByPracticeSessionIdAndItemOrderAndQuestionVersionId(String id, int order, String versionId);
    List<PracticeSessionItem> findByPracticeSessionIdOrderByItemOrderAsc(String practiceSessionId);
}
