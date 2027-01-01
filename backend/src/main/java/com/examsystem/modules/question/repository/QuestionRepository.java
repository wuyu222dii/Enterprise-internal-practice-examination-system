package com.examsystem.modules.question.repository;

import com.examsystem.modules.question.entity.Question;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QuestionRepository extends JpaRepository<Question, String> {
    @Query("select q.questionBankId from Question q where q.id = :id")
    java.util.Optional<String> bankIdFor(@Param("id") String id);

    @Query("""
            select q from Question q
            where q.questionBankId = :bankId and (:category = '' or q.categoryId = :category)
              and (:keyword = '' or exists (
                select 1 from QuestionVersion v where v.questionId = q.id
                  and v.versionNo = (select max(t.versionNo) from QuestionVersion t where t.questionId=q.id)
                  and locate(lower(:keyword), lower(v.stem)) > 0))
            order by q.createdAt desc, q.id
            """)
    Page<Question> search(@Param("bankId") String bankId, @Param("keyword") String keyword,
                          @Param("category") String categoryId, Pageable pageable);

    long countByQuestionBankIdAndStatus(String questionBankId, String status);
}
