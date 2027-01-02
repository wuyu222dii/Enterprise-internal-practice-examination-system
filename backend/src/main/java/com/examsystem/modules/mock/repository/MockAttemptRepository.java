package com.examsystem.modules.mock.repository;

import com.examsystem.modules.mock.entity.MockAttempt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MockAttemptRepository extends JpaRepository<MockAttempt, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MockAttempt> findLockedById(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MockAttempt> findLockedByEmployeeIdAndStatus(String employeeId, String status);
    Page<MockAttempt> findByEmployeeIdOrderByCreatedAtDesc(String employeeId, Pageable pageable);

    List<MockAttempt> findByStatusAndExpiresAtBefore(String status, Instant expiresAt);
}
