package com.examsystem.modules.organization.repository;

import com.examsystem.modules.organization.entity.EmployeeCredentialBatch;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;

public interface EmployeeCredentialBatchRepository extends JpaRepository<EmployeeCredentialBatch, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    java.util.Optional<EmployeeCredentialBatch> findLockedById(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<EmployeeCredentialBatch> findByFileKeyIsNotNull();
}
