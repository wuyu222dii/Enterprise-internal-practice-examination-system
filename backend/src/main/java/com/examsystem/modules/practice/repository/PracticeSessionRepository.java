package com.examsystem.modules.practice.repository;

import com.examsystem.modules.practice.entity.PracticeSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;

public interface PracticeSessionRepository extends JpaRepository<PracticeSession, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PracticeSession> findLockedById(String id);

    Optional<PracticeSession> findByEmployeeIdAndStatus(String employeeId, String status);
    Page<PracticeSession> findByEmployeeIdOrderByCreatedAtDesc(String employeeId, Pageable pageable);
}
