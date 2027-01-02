package com.examsystem.modules.outage.repository;

import com.examsystem.modules.outage.entity.OutageEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface OutageEventRepository extends JpaRepository<OutageEvent, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OutageEvent> findLockedById(String id);

    Page<OutageEvent> findAllByOrderByCreatedAtDesc(Pageable pageable);

    boolean existsByStatusAndSource(String status, String source);

    List<OutageEvent> findByStatus(String status);

    @Query("select e.id from OutageEvent e where e.status = 'detected' order by e.id")
    List<String> pendingEventIds();
}
