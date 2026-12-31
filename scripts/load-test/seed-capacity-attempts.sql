-- PERF-04 fixture: 2,000 assignees x 10 completed attempts = 20,000 attempt rows
-- plus matching official results. Paper items are omitted; export only needs
-- attempts, results and assignment snapshots.
--
-- psql -v isolated=1 -v exam_id="$EXPORT_EXAM_ID" -f scripts/load-test/seed-capacity-attempts.sql
\set ON_ERROR_STOP on
BEGIN;
SELECT set_config('fixture.export_exam', :'exam_id', true);
SELECT set_config('fixture.isolated', :'isolated', true);
DO $$
DECLARE
    exam text := current_setting('fixture.export_exam');
BEGIN
    IF current_setting('fixture.isolated') <> '1'
       OR EXISTS (SELECT 1 FROM field_encryption_state WHERE key_check IS NOT NULL)
       OR EXISTS (SELECT 1 FROM exam_attempts WHERE exam_id = exam)
       OR (SELECT count(*) FROM exams e JOIN exam_assignments a ON e.published_version_id=a.published_version_id
           WHERE e.id=exam AND e.created_by='emp_load_admin' AND e.description='CAP-01 fixture'
             AND a.employee_id ~ '^emp_cap_[0-9]+$') <> 2000 THEN
        RAISE EXCEPTION 'Expected a fresh CAPADMIN fixture before enabling field encryption';
    END IF;
END $$;

INSERT INTO exam_attempts (
    id, exam_id, employee_id, published_version_id, attempt_number,
    attempt_status, started_at, expires_at, submitted_at, submit_reason,
    voided, compensation_seconds
)
SELECT
    'eat_cap_' || emp || '_' || n,
    e.id,
    'emp_cap_' || emp,
    e.published_version_id,
    n,
    'completed',
    NOW() - ((11 - n) || ' hours')::interval,
    NOW() - ((11 - n) || ' hours')::interval + INTERVAL '2 hours',
    NOW() - ((11 - n) || ' hours')::interval + INTERVAL '45 minutes',
    'manual',
    FALSE,
    0
FROM exams e
CROSS JOIN generate_series(1, 2000) AS emp
CROSS JOIN generate_series(1, 10) AS n
WHERE e.id = :'exam_id';

-- Include 100 scored answers per attempt so export exercises real answer counting.
-- Only the last attempt passes, so no employee is assigned a retry after passing.
WITH scores AS (
    SELECT emp, n, CASE WHEN n=10 THEN 60 + emp % 40 ELSE 50 + (emp+n) % 10 END AS score
    FROM generate_series(1, 2000) AS emp CROSS JOIN generate_series(1, 10) AS n
), details AS MATERIALIZED (
    SELECT score, jsonb_agg(jsonb_build_object('userAnswer', CASE WHEN item <= score THEN '["B"]'::jsonb
        WHEN item = 100 THEN '[]'::jsonb ELSE '["A"]'::jsonb END, 'isCorrect', item <= score,
        'answerVersion', 1, 'itemOrder', item) ORDER BY item) AS payload
    FROM generate_series(50,99) AS score CROSS JOIN generate_series(1,100) AS item GROUP BY score
)
INSERT INTO exam_results (id, exam_attempt_id, total_score, max_score, passed, detail_json, official_valid)
SELECT
    'ers_cap_' || emp || '_' || n,
    'eat_cap_' || emp || '_' || n,
    score,
    100,
    score >= 60,
    payload,
    TRUE
FROM scores JOIN details USING (score);

COMMIT;

SELECT
    (SELECT count(*) FROM exam_assignments a
       JOIN exam_published_versions v ON v.id = a.published_version_id
      WHERE v.exam_id = :'exam_id') AS assignments,
    (SELECT count(*) FROM exam_attempts WHERE exam_id = :'exam_id') AS attempts,
    (SELECT count(*) FROM exam_results r
       JOIN exam_attempts a ON a.id = r.exam_attempt_id
      WHERE a.exam_id = :'exam_id') AS results;
