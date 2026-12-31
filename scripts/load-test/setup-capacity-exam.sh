#!/usr/bin/env bash
# Builds the CAP-01 exam on top of scripts/load-test/seed-capacity.sql:
#   50 rule lines x 2 questions = 100-question paper, 10 attempts, 2,000 selected assignees.
#
# Also reports the two CAP-01 timings that requirement 17.2 caps:
#   - publish preflight and freeze over 50 rules / 50,000 candidate versions  (<= 30s)
#   - 2,000-assignee expansion                                               (<= 10s)
#
# Usage: scripts/load-test/setup-capacity-exam.sh
# Prints the created exam id on the last line so the k6 scripts can consume it.
set -euo pipefail

BASE="${BASE_URL:-http://localhost:8088/api/v1}"
ADMIN_NO=CAPADMIN
# Synthetic test administrator on the isolated capacity fixture.
ADMIN_PASSWORD="${ADMIN_PASSWORD:-Admin@123}"
ASSIGNEE_COUNT=2000
RULE_LINES=50
DRAW_PER_LINE=2

log() { printf '%s\n' "$*" >&2; }

api() {
  local method="$1" path="$2" body="${3:-}"
  printf 'Authorization: Bearer %s\n' "$TOKEN" | curl -fsS -X "$method" "$BASE$path" \
    -H @- -H 'Content-Type: application/json' --data-binary "$body"
}

TOKEN="$(ADMIN_PASSWORD="$ADMIN_PASSWORD" jq -nc \
  '{employeeNo:"CAPADMIN",password:env.ADMIN_PASSWORD,clientType:"adminWeb"}' |
  curl -fsS "$BASE/auth/login" -H 'Content-Type: application/json' --data-binary @- |
  jq -er '.data | select(.session.employeeId=="emp_load_admin") | .token')"
log "logged in as $ADMIN_NO"
# --- create draft ---------------------------------------------------------------
EXAM_ID="$(api POST /admin/exams \
  '{"title":"容量压测考试","description":"CAP-01 fixture"}' | jq -r '.data.id')"
[[ -n "$EXAM_ID" && "$EXAM_ID" != "null" ]] || { log "exam creation failed"; exit 1; }
log "created exam $EXAM_ID"

# Open immediately and keep the window wide enough for a 30-minute sustained run.
OPEN_START_AT="$(date -u -v-1M '+%Y-%m-%dT%H:%M:%SZ' 2>/dev/null || date -u -d '1 minute ago' '+%Y-%m-%dT%H:%M:%SZ')"
STOP_ATTEMPT_AT="$(date -u -v+8H '+%Y-%m-%dT%H:%M:%SZ' 2>/dev/null || date -u -d '8 hours' '+%Y-%m-%dT%H:%M:%SZ')"

api PUT "/admin/exams/$EXAM_ID/wizard/basic" \
  "$(jq -nc --arg open "$OPEN_START_AT" --arg stop "$STOP_ATTEMPT_AT" \
     '{title:"容量压测考试", description:"CAP-01 fixture", openStartAt:$open, stopAttemptAt:$stop}')" >/dev/null

# 50 rule lines, each drawing 2 questions -> a 100-question paper.
RULES="$(jq -nc \
  --argjson lines "$RULE_LINES" \
  --argjson draw "$DRAW_PER_LINE" \
  '{
     durationMinutes: 120,
     maxAttempts: 10,
     passingScore: 60,
     ruleLines: [range(0; $lines) | {bankId: ("qb_cap_" + ((. / 10 | floor) + 1 | tostring)), categoryId: ("cat_cap_" + ((. + 1)|tostring)), type: "singleChoice", drawCount: $draw, scorePerQuestion: 1}]
   }')"
api PUT "/admin/exams/$EXAM_ID/wizard/rules" "$RULES" >/dev/null
log "configured $RULE_LINES rule lines"

api PUT "/admin/exams/$EXAM_ID/wizard/visibility" \
  '{"showScore":true,"showPassConclusion":true,"showAnswers":false,"showExplanation":false}' >/dev/null

# Measure preview through the actual expansion in preflight, not just storing the draft ids.
ASSIGNEES="$(jq -nc --argjson count "$ASSIGNEE_COUNT" \
  '{mode:"selected",employeeIds:[range(1;$count+1) | "emp_cap_" + (.|tostring)]}')"
clock_seconds() { python3 -c 'import time; print(time.perf_counter())'; }
start=$(clock_seconds)
api PUT "/admin/exams/$EXAM_ID/wizard/assignees" "$ASSIGNEES" >/dev/null
preflight_start=$(clock_seconds)
preflight="$(api POST "/admin/exams/$EXAM_ID/preflight")"
preview_end=$(clock_seconds)
if ! jq -e '.data | .ready and .assigneeCount==2000 and .totalQuestions==100 and .totalScore==100' \
    >/dev/null <<<"$preflight"; then
  log "Incomplete preflight: $(jq -c '.data.issues' <<<"$preflight")"
  exit 1
fi
api POST "/admin/exams/$EXAM_ID/publish" >/dev/null
python3 - "$start" "$preflight_start" "$preview_end" "$(clock_seconds)" >&2 <<'CHECK'
import sys
start, preflight, preview, published = map(float,sys.argv[1:])
print(f"CAP-01 assignees_preview_s={preview-start:.3f} preflight_freeze_s={published-preflight:.3f}")
if preview-start > 10 or published-preflight > 30:
    sys.exit("CAP-01 timing limit exceeded")
CHECK
printf '%s\n' "$EXAM_ID"
