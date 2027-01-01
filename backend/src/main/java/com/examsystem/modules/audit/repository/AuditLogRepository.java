package com.examsystem.modules.audit.repository;

import com.examsystem.modules.audit.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import jakarta.persistence.QueryHint;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.stream.Stream;

public interface AuditLogRepository extends JpaRepository<AuditLog, String> {
    Page<AuditLog> findAllByOrderByOccurredAtDesc(Pageable pageable);

    String FILTERED = """
            SELECT a FROM AuditLog a
            WHERE (:actionType = '' OR a.actionType = :actionType)
              AND (:targetType = '' OR a.targetType = :targetType)
              AND (:targetId = '' OR a.targetId = :targetId)
              AND (a.chainSeq IS NULL OR a.chainSeq <= :snapshot)
            ORDER BY a.occurredAt DESC, a.id DESC
            """;

    @Query(FILTERED)
    Page<AuditLog> search(
            @Param("actionType") String actionType,
            @Param("targetType") String targetType,
            @Param("targetId") String targetId,
            @Param("snapshot") long snapshot,
            Pageable pageable
    );

    @Query(FILTERED)
    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "500"))
    Stream<AuditLog> streamForExport(@Param("actionType") String actionType, @Param("targetType") String targetType,
                                     @Param("targetId") String targetId, @Param("snapshot") long snapshot);

    List<AuditLog> findByChainSeqIsNotNullOrderByChainSeqAsc();
}
