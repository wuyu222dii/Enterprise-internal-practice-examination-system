-- One live counter per employee and logical question. Retain all historical answer/version links.
ALTER TABLE wrong_book_entries ADD COLUMN question_id VARCHAR(32) REFERENCES questions(id);
ALTER TABLE wrong_book_entries ADD COLUMN wrong_count INTEGER NOT NULL DEFAULT 1;
ALTER TABLE wrong_book_entries ADD COLUMN last_wrong_at TIMESTAMPTZ;
UPDATE wrong_book_entries w SET question_id = (
    SELECT v.question_id FROM question_versions v WHERE v.id = w.question_version_id
), last_wrong_at = updated_at;

-- Previously a correct answer removed the row. Recover retained wrong answers as cleared history.
INSERT INTO wrong_book_entries (id, employee_id, question_id, question_version_id, status, updated_at, last_wrong_at)
SELECT MIN(a.id), s.employee_id, v.question_id, a.question_version_id,
       'cleared', MAX(a.answered_at), MAX(a.answered_at)
FROM practice_answers a JOIN practice_sessions s ON s.id = a.practice_session_id
JOIN question_versions v ON v.id = a.question_version_id
WHERE NOT a.is_correct AND NOT EXISTS (
    SELECT 1 FROM wrong_book_entries w
    WHERE w.employee_id = s.employee_id AND w.question_version_id = a.question_version_id
)
GROUP BY s.employee_id, v.question_id, a.question_version_id;

-- Archive superseded rows without deleting them. Only the latest row owns the logical counter.
UPDATE wrong_book_entries w SET status = 'cleared', question_id = NULL
WHERE EXISTS (
    SELECT 1 FROM wrong_book_entries newer
    WHERE newer.employee_id = w.employee_id AND newer.question_id = w.question_id
      AND (newer.updated_at > w.updated_at OR (newer.updated_at = w.updated_at AND newer.id > w.id))
);
UPDATE wrong_book_entries w SET wrong_count = (
    SELECT GREATEST(1, COUNT(*)) FROM practice_answers a
    JOIN practice_sessions s ON s.id = a.practice_session_id
    JOIN question_versions v ON v.id = a.question_version_id
    WHERE NOT a.is_correct AND s.employee_id = w.employee_id AND v.question_id = w.question_id
) WHERE w.question_id IS NOT NULL;
CREATE UNIQUE INDEX idx_wrong_book_logical ON wrong_book_entries(employee_id, question_id);

-- Earlier clients left current_index at zero. Resume at the first unanswered item.
UPDATE practice_sessions s SET current_index = COALESCE((
    SELECT MIN(i.item_order) - 1 FROM practice_session_items i
    WHERE i.practice_session_id = s.id AND NOT EXISTS (
        SELECT 1 FROM practice_answers a WHERE a.practice_session_id = s.id
        AND a.question_version_id = i.question_version_id
    )
), s.question_count) WHERE s.status = 'in_progress';
UPDATE practice_sessions SET status = 'finished', finished_at = CURRENT_TIMESTAMP
WHERE status = 'in_progress' AND current_index = question_count;
