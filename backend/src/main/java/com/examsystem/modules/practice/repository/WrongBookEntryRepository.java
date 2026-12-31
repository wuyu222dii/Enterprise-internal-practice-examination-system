package com.examsystem.modules.practice.repository;

import com.examsystem.modules.practice.entity.WrongBookEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface WrongBookEntryRepository extends JpaRepository<WrongBookEntry, String> {
    Optional<WrongBookEntry> findByEmployeeIdAndQuestionId(String employeeId, String questionId);

    @Query("""
            select w from WrongBookEntry w join Question q on q.id = w.questionId
            join QuestionBank b on b.id = q.questionBankId
            where w.employeeId = :employee and (:bank is null or b.id = :bank)
            and (:history = true or (w.status = 'pending' and q.status = 'active'
                and b.status = 'active' and b.practiceEnabled = true))
            order by w.lastWrongAt desc, w.id
            """)
    Page<WrongBookEntry> list(@Param("employee") String employee, @Param("bank") String bank,
                              @Param("history") boolean history, Pageable page);

    @Query("""
            select w.questionId from WrongBookEntry w join Question q on q.id = w.questionId
            where w.employeeId = :employee and w.status = 'cleared' and w.reviewDueAt <= :now
            and q.questionBankId = :bank order by w.reviewDueAt, w.id
            """)
    List<String> dueIds(@Param("employee") String employee, @Param("bank") String bank,
                        @Param("now") java.time.Instant now);

    @Query("select w.questionId from WrongBookEntry w where w.employeeId = :employee and w.status = 'pending'")
    List<String> pendingIds(@Param("employee") String employee);
}
