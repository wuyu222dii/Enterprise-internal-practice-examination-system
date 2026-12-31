package com.examsystem.modules.question.repository;

import com.examsystem.modules.question.entity.QuestionBank;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;
import java.util.List;

public interface QuestionBankRepository extends JpaRepository<QuestionBank, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<QuestionBank> findLockedById(String id);

    List<QuestionBank> findByStatusOrderByNameAsc(String status);
    List<QuestionBank> findByPracticeEnabledTrueAndStatus(String status);
    List<QuestionBank> findByMockEnabledTrueAndStatus(String status);
}
