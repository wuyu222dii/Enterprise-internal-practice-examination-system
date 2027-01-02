package com.examsystem.modules.practice.repository;

import com.examsystem.modules.practice.entity.WrongBookEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WrongBookEntryRepository extends JpaRepository<WrongBookEntry, String> {
    Optional<WrongBookEntry> findByEmployeeIdAndQuestionId(String employeeId, String questionId);

    interface WrongBookRow {
        WrongBookEntry getEntry();
        String getBankId();
        String getQuestionStatus();
        String getVersionId();
        String getStem();
        String getQuestionType();
        String getCategoryName();
        String getKnowledgePointName();
    }

    @Query("""
            select w as entry, b.id as bankId, q.status as questionStatus, v.id as versionId,
                   v.stem as stem, v.type as questionType, v.categoryNameSnapshot as categoryName,
                   v.knowledgePointNameSnapshot as knowledgePointName
            from WrongBookEntry w join Question q on q.id = w.questionId
            join QuestionBank b on b.id = q.questionBankId
            join QuestionVersion v on v.questionId = q.id
            where w.employeeId = :employee and (:bank is null or b.id = :bank)
            and ((:history = true and v.id = w.questionVersionId
                    and (:category is null or v.categoryIdSnapshot = :category)
                    and (:point is null or v.knowledgePointIdSnapshot = :point))
                or (:history = false and w.status = 'pending' and b.status = 'active' and b.practiceEnabled = true
                    and q.status = 'active' and v.status = 'active'
                    and v.versionNo = (select max(x.versionNo) from QuestionVersion x where x.questionId = q.id)
                    and (:category is null or q.categoryId = :category)
                    and (:point is null or q.knowledgePointId = :point)))
            order by w.lastWrongAt desc, w.id
            """)
    Page<WrongBookRow> list(@Param("employee") String employee, @Param("bank") String bank,
                            @Param("category") String category, @Param("point") String point,
                            @Param("history") boolean history, Pageable page);

    @Query("""
            select w.questionId from WrongBookEntry w join Question q on q.id = w.questionId
            where w.employeeId = :employee and w.status = 'cleared' and w.reviewDueAt <= :now
            and q.questionBankId = :bank order by w.reviewDueAt, w.id
            """)
    List<String> dueIds(@Param("employee") String employee, @Param("bank") String bank,
                        @Param("now") Instant now);

    @Query("select w.questionId from WrongBookEntry w where w.employeeId = :employee and w.status = 'pending'")
    List<String> pendingIds(@Param("employee") String employee);
}
