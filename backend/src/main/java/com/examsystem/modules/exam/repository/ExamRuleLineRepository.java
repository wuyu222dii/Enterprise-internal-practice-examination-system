package com.examsystem.modules.exam.repository;

import com.examsystem.modules.exam.entity.ExamRuleLine;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ExamRuleLineRepository extends JpaRepository<ExamRuleLine, String> {
    @Query("select coalesce(sum(r.drawCount), 0) from ExamRuleLine r where r.publishedVersionId = ?1")
    int expectedItemCount(String publishedVersionId);

    List<ExamRuleLine> findByPublishedVersionIdOrderByLineOrderAsc(String publishedVersionId);
}
