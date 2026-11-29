#!/usr/bin/env bash
# Run against the disposable Compose CI stack with the backend idle.
set -euo pipefail

scratch=$(mktemp -d)
restore_db="agentos_restore_$(python3 -c 'import uuid; print(uuid.uuid4().hex)')"
created=false

cleanup() {
  local result=$?
  if [[ "$created" == true ]]; then
    docker compose exec -T postgres sh -ec 'dropdb -U "$POSTGRES_USER" "$1"' sh "$restore_db" ||
      result=1
  fi
  rm -rf -- "$scratch"
  exit "$result"
}
trap cleanup EXIT

inspect_db() {
  docker compose exec -T postgres sh -ec '
    psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "${1:-$POSTGRES_DB}"
  ' sh "$1" <<'SQL'
SELECT 'migration', installed_rank, version, checksum, success
FROM flyway_schema_history ORDER BY installed_rank;
SELECT 'organizations', count(*) FROM organizations
UNION ALL SELECT 'accounts', count(*) FROM human_accounts
UNION ALL SELECT 'missions', count(*) FROM missions
UNION ALL SELECT 'tasks', count(*) FROM tasks
UNION ALL SELECT 'plan receipts', count(*) FROM mission_plan_proposal_receipts
ORDER BY 1;
SQL
}

inspect_db "" > "$scratch/expected"
docker compose exec -T postgres sh -ec '
  pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom
' > "$scratch/database.dump"
docker compose exec -T postgres sh -ec '
  createdb -U "$POSTGRES_USER" --template=template0 "$1"
' sh "$restore_db"
created=true
docker compose exec -T postgres sh -ec '
  pg_restore --exit-on-error --single-transaction -U "$POSTGRES_USER" -d "$1"
' sh "$restore_db" < "$scratch/database.dump"
inspect_db "$restore_db" > "$scratch/restored"
if ! cmp -s "$scratch/expected" "$scratch/restored"; then
  echo 'Restored migration history or representative table counts differ.' >&2
  exit 1
fi
echo 'Restored PostgreSQL migration history and representative table counts match.'
