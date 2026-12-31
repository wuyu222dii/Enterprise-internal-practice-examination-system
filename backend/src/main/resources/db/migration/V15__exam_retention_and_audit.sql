-- Previous deployments did not reliably timestamp the end of an exam.
-- Unknown dates must never put a historical paper into the deletion queue.
ALTER TABLE exams ADD COLUMN closed_at TIMESTAMPTZ;
ALTER TABLE exam_attempts ADD COLUMN review_disclosed_at TIMESTAMPTZ;
ALTER TABLE audit_logs ADD COLUMN actor_role VARCHAR(24);
ALTER TABLE audit_logs ADD COLUMN outcome VARCHAR(24);

-- One row serializes appends across service instances, including the first append.
CREATE TABLE audit_chain_state (
    id INTEGER PRIMARY KEY,
    last_seq BIGINT NOT NULL,
    last_hash VARCHAR(64),
    retained_after BIGINT NOT NULL DEFAULT 0,
    anchor_hash VARCHAR(64)
);
INSERT INTO audit_chain_state (id, last_seq, last_hash)
SELECT 1, COALESCE(MAX(chain_seq), 0),
       (SELECT content_hash FROM audit_logs WHERE chain_seq IS NOT NULL ORDER BY chain_seq DESC LIMIT 1)
FROM audit_logs;
