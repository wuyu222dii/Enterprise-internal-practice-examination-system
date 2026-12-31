#!/usr/bin/env bash
# One isolated run. Requires pre-migration export fixtures and a disposable, now encrypted DB.
set -euo pipefail
cd "$(dirname "$0")"
abort_run() { printf '%s\n' "$*" >&2; exit 1; }
[[ ${ISOLATED_LOAD_TEST:-} == 1 ]] || abort_run 'Set ISOLATED_LOAD_TEST=1 only on a disposable test stack.'
: "${BASE_URL:?Set the isolated internal API URL}" "${PGDATABASE:?Set the isolated psql database}" \
  "${EXPORT_EXAM_ID:?Prepare the independent export exam before the first encryption migration}"
[[ "$EXPORT_EXAM_ID" =~ ^exm_[a-f0-9]{16}$ ]] || abort_run 'Invalid export fixture ID'
for tool in k6 jq psql python3 curl; do command -v "$tool" >/dev/null || abort_run "$tool is required"; done
export VUS="${VUS:-500}" DURATION="${DURATION:-30m}" SAVE_INTERVAL_SECONDS=20 K6_NO_USAGE_REPORT=true
[[ "$VUS" =~ ^[1-9][0-9]{0,2}$ && "$VUS" -le 500 ]] || abort_run 'Use 1 to 500 distinct employees'
export RATE="$VUS" COUNT="$VUS" EXAM_ID="$EXPORT_EXAM_ID"
unset RUN_ID CHECK_EXPIRED
run_id="perf-$(date +%s)-$$"
printf 'run=%s VUS=%s DURATION=%s export=%s\n' "$run_id" "$VUS" "$DURATION" "$EXPORT_EXAM_ID"

database() {
  psql -XqAt -v ON_ERROR_STOP=1 -v exam_id="$EXAM_ID" -v employees="$VUS" -v run_id="$run_id" -v duration="$DURATION" "$@"
}
run_k6() {
  k6 run -q --summary-trend-stats='min,med,p(95),p(99),max,count' "$@"
}
verify_exam() { database -v scenario="$1" -f verify-capacity.sql; }
new_exam() {
  EXAM_ID=$(./setup-capacity-exam.sh)
  [[ "$EXAM_ID" != "$EXPORT_EXAM_ID" && "$EXAM_ID" =~ ^exm_[a-f0-9]{16}$ ]] || abort_run 'Missing independent exam'
  local empty
  empty="$(database <<'SQL'
SELECT EXISTS (SELECT 1 FROM exams WHERE id=:'exam_id' AND created_by='emp_load_admin'
  AND description='CAP-01 fixture' AND published_version_id IS NOT NULL)
  AND NOT EXISTS (SELECT 1 FROM exam_attempts WHERE exam_id=:'exam_id');
SQL
)"
  [[ "$empty" == t ]] || abort_run 'API and database mismatch, or exam already used'
  printf '%s exam=%s\n' "$1" "$EXAM_ID"
}

ready="$(database <<'SQL'
SELECT EXISTS (SELECT 1 FROM field_encryption_state WHERE key_check IS NOT NULL)
  AND (SELECT count(*) FROM employees WHERE employee_no ~ '^CAP[0-9]{5}$' AND status='active')=5000
  AND (SELECT count(*) FROM (SELECT question_bank_id FROM questions
      WHERE question_bank_id ~ '^qb_cap_[1-5]$' AND status='active'
      GROUP BY question_bank_id HAVING count(*)=10000) banks)=5
  AND (SELECT count(*) FROM exams e JOIN exam_attempts a ON e.id=a.exam_id
      JOIN exam_results r ON a.id=r.exam_attempt_id WHERE e.id=:'exam_id' AND e.created_by='emp_load_admin'
        AND e.description='CAP-01 fixture' AND a.id ~ '^eat_cap_[0-9]+_[0-9]+$')=20000;
SQL
)"
[[ "$ready" == t ]] || abort_run 'Expected encrypted capacity database and complete export fixture'

new_exam PERF-01
RUN_ID="$run_id" run_k6 perf01-sustained.js
verify_exam sustained

new_exam PERF-02
PHASE=open run_k6 perf02-burst.js
verify_exam open
run_k6 prepare-attempts.js
PHASE=submit run_k6 perf02-burst.js
verify_exam manual

new_exam PERF-03
run_k6 perf03-expiry.js
# Change only the expiry of these freshly opened synthetic attempts. Never backdate the deadline.
database <<'SQL'
BEGIN;
SET LOCAL fixture.exam = :'exam_id';
SET LOCAL fixture.people = :'employees';
DO $$
DECLARE
  affected int;
BEGIN
  UPDATE exam_attempts a SET expires_at = date_trunc('second', now()) + interval '60 seconds'
  FROM exams e WHERE e.id = current_setting('fixture.exam') AND e.created_by='emp_load_admin'
    AND e.description='CAP-01 fixture' AND a.exam_id=e.id AND a.attempt_status='inProgress'
    AND a.employee_id ~ '^emp_cap_[0-9]+$' AND a.attempt_number=1;
  GET DIAGNOSTICS affected = ROW_COUNT;
  IF affected <> current_setting('fixture.people')::int THEN RAISE EXCEPTION 'Incomplete expiry fixture'; END IF;
END $$;
COMMIT;
SQL
CHECK_EXPIRED=1 run_k6 perf03-expiry.js
# Wait until the database deadline. Verify actual timestamps rather than measuring the sleep.
database <<'SQL'
SELECT pg_sleep(greatest(0, extract(epoch FROM min(expires_at)+interval '60 seconds'-clock_timestamp())))
FROM exam_attempts WHERE exam_id=:'exam_id';
SQL
verify_exam timeout

EXAM_ID="$EXPORT_EXAM_ID"
job_log=$(mktemp)
trap 'rm -f "$job_log"' EXIT
run_k6 --console-output "$job_log" perf04-export.js
job_id=$(sed -nE 's/.*job=(exp_[a-f0-9]{16}).*/\1/p' "$job_log")
python3 verify-export.py "$job_id"
printf 'API and database checks finished. Record browser timings and environment evidence separately.\n'
