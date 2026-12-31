#!/usr/bin/env bash
set -euo pipefail
umask 077
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
dir="${1:?Usage: restore.sh backup-directory}"
: "${EXAM_BACKUP_CERT:?Provide recipient certificate}" "${EXAM_RESTORE_KEY:?Provide offline private key}"
db="${PGDATABASE:?Specify a new empty target database}"
[[ "$db" =~ ^[a-zA-Z_][a-zA-Z_0-9]*$ ]] || exit 2
pg() {
  if [[ -n "${PGHOST:-}" ]]; then "$@"
  else docker compose -f "$ROOT/docker-compose.yml" exec -T -e PGUSER=exam postgres "$@"; fi
}
decrypt() {
  openssl cms -decrypt -binary -inform DER -recip "$EXAM_BACKUP_CERT" -inkey "$EXAM_RESTORE_KEY" -in "$1"
}
# Verify authentication before handing plaintext to pg_restore or extracting any objects.
[[ "$(pg psql -XAt -d "$db" -c "SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace")" == 0 ]] ||
  { echo 'Refusing to overwrite an existing database' >&2; exit 1; }
decrypt "$dir/database.cms" >/dev/null
if [[ -f "$dir/objects.cms" ]]; then
  : "${EXAM_RESTORE_OBJECTS:?Specify a new directory for recovered files}"
  decrypt "$dir/objects.cms" >/dev/null
  mkdir -m 700 "$EXAM_RESTORE_OBJECTS"
  decrypt "$dir/objects.cms" | tar -xf - -C "$EXAM_RESTORE_OBJECTS"
fi
decrypt "$dir/database.cms" | pg pg_restore -d "$db" --no-owner --no-privileges --single-transaction --exit-on-error
echo "Start the restored service once with EXAM_RESTORE_ID=restore_$(openssl rand -hex 8) and an empty session store."
