package com.examsystem.modules.audit.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

@Repository
public class AuditChainRepository {

    public record State(long lastSeq, String lastHash, long retainedAfter, String anchorHash) {
    }

    private record Anchor(long sequence, String hash) {
    }

    private final JdbcTemplate jdbc;

    public AuditChainRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long currentSequence() {
        return jdbc.queryForObject("SELECT last_seq FROM audit_chain_state WHERE id=1", Long.class);
    }

    public State lockState() {
        return jdbc.queryForObject("""
                SELECT last_seq, last_hash, retained_after, anchor_hash
                FROM audit_chain_state WHERE id=1 FOR UPDATE
                """, (row, index) -> new State(row.getLong("last_seq"), row.getString("last_hash"),
                row.getLong("retained_after"), row.getString("anchor_hash")));
    }

    public void advance(long sequence, String hash) {
        jdbc.update("UPDATE audit_chain_state SET last_seq=?, last_hash=? WHERE id=1", sequence, hash);
    }

    public long countUnlinked() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE chain_seq IS NULL", Long.class);
    }

    public boolean hasExpired(Instant cutoff) {
        return !jdbc.queryForList("SELECT id FROM audit_logs WHERE occurred_at < ? LIMIT 1",
                Timestamp.from(cutoff)).isEmpty();
    }

    // The caller holds the verified chain lock. Preserve the last hash of the contiguous expired prefix.
    public int expirePrefix(Instant cutoff) {
        Timestamp limit = Timestamp.from(cutoff);
        var anchors = jdbc.query("""
                SELECT chain_seq, content_hash FROM audit_logs WHERE occurred_at < ?
                AND chain_seq < COALESCE(
                    (SELECT MIN(chain_seq) FROM audit_logs WHERE occurred_at >= ?), 9223372036854775807)
                ORDER BY chain_seq DESC LIMIT 1
                """, (row, index) -> new Anchor(row.getLong("chain_seq"), row.getString("content_hash")), limit, limit);
        if (anchors.isEmpty()) {
            return 0;
        }
        Anchor anchor = anchors.get(0);
        int deleted = jdbc.update("DELETE FROM audit_logs WHERE chain_seq <= ?", anchor.sequence());
        jdbc.update("UPDATE audit_chain_state SET retained_after=?, anchor_hash=? WHERE id=1",
                anchor.sequence(), anchor.hash());
        return deleted;
    }
}
