#!/usr/bin/env bash
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
: "${EXAM_BACKUP_CERT:?Provide the backup recipient public certificate}"
BACKUP_DIR="${BACKUP_DIR:-$ROOT/scripts/ops/backups}"
mkdir -p "$BACKUP_DIR"
name="$(date -u +%Y%m%dT%H%M%SZ)"
tmp="$(mktemp -d "$BACKUP_DIR/.partial.XXXXXXXX")"
trap 'rm -f "$tmp/database.cms" "$tmp/objects.cms"; rmdir "$tmp" 2>/dev/null || true' EXIT
encrypt() {
  openssl cms -encrypt -binary -aes-256-gcm -outform DER "$EXAM_BACKUP_CERT"
}
dump() {
  if [[ -n "${PGHOST:-}" ]]; then
    pg_dump -Fc --no-owner --no-privileges "${PGDATABASE:?Specify source database}"
  else
    docker compose -f "$ROOT/docker-compose.yml" exec -T postgres pg_dump -Fc --no-owner --no-privileges -U exam exam_system
  fi
}
dump | encrypt >"$tmp/database.cms"
# Copy only logical object prefixes. Never take a Redis, raw MinIO or credentials snapshot.
if [[ -n "${EXAM_OBJECT_ROOT:-}" ]]; then
  [[ -d "$EXAM_OBJECT_ROOT" && -r "$EXAM_OBJECT_ROOT" ]] || { echo 'Cannot read object root' >&2; exit 1; }
  prefixes=()
  for prefix in imports exports; do
    [[ ! -d "$EXAM_OBJECT_ROOT/$prefix" ]] || prefixes+=("$prefix")
  done
  if (( ${#prefixes[@]} )); then
    tar -C "$EXAM_OBJECT_ROOT" --exclude='credentials' --exclude='.partial-*' -cf - "${prefixes[@]}" | encrypt >"$tmp/objects.cms"
  fi
fi
[[ ! -e "$BACKUP_DIR/$name" ]] || { echo 'Backup already exists' >&2; exit 1; }
mv "$tmp" "$BACKUP_DIR/$name"
trap - EXIT
echo "$BACKUP_DIR/$name"
