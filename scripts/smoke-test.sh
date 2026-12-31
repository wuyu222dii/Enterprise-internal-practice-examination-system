#!/usr/bin/env bash
# Isolated local admin fixture only. Do not log session data, tokens or SMS responses.
set -euo pipefail
base="${BASE_URL:-http://localhost:8088/api/v1}"
[[ "$base" =~ ^http://(localhost|127[.]0[.]0[.]1):[0-9]+/api/v1$ ]] || { echo 'Local API required' >&2; exit 1; }
password="${ADMIN_PASSWORD:-Admin@123}"
post() { curl -fsS -H 'Content-Type: application/json' --data-binary @- "$base$1"; }
session=$(SMOKE_PASSWORD="$password" jq -nc '{employeeNo:"ADMIN001",clientType:"adminWeb",password:env.SMOKE_PASSWORD}' | post /auth/login)
token=$(jq -er '.data.token | select(length>0)' <<<"$session")
authenticated() {
  local path="$1"
  shift
  printf 'Authorization: Bearer %s\n' "$token" | curl -fsS -H @- "$base$path" "$@"
}
authenticated /auth/session | jq -e '.data.session.employeeNo=="ADMIN001"' >/dev/null
if jq -e '.data.session.mustChangePassword' <<<"$session" >/dev/null; then
  [[ "$password" == 'Admin@123' ]] || { echo 'Change the initial password in the admin app' >&2; exit 1; }
  authenticated /auth/change-password -H 'Content-Type: application/json' \
    -d '{"currentPassword":"Admin@123","newPassword":"Admin@12345"}' >/dev/null
fi
for path in /departments '/employees?page=1&pageSize=5' '/admin/audit-logs?page=1&pageSize=5'; do
  authenticated "$path" | jq -e '.data!=null' >/dev/null
done
authenticated /auth/logout -X POST >/dev/null
if [[ "${LOCAL_MOCK_SMS:-0}" == 1 ]]; then
  printf '%s' '{"phone":"13800000001","purpose":"resetPassword"}' | post /auth/sms/send >/dev/null
  printf '%s' '{"phone":"13800000001","code":"123456","purpose":"resetPassword"}' |
    post /auth/sms/verify | jq -e '.data.verificationToken | length>0' >/dev/null
fi
echo "Local API smoke test passed"
