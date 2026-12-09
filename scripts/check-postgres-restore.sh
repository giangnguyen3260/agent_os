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
SET TIME ZONE 'UTC';
SELECT 'migration', installed_rank, version, checksum, success
FROM flyway_schema_history ORDER BY installed_rank;
SELECT 'organizations', count(*) FROM organizations
UNION ALL SELECT 'accounts', count(*) FROM human_accounts
UNION ALL SELECT 'missions', count(*) FROM missions
UNION ALL SELECT 'tasks', count(*) FROM tasks
UNION ALL SELECT 'plan receipts', count(*) FROM mission_plan_proposal_receipts
UNION ALL SELECT 'model grants', count(*) FROM agent_model_grants
UNION ALL SELECT 'start dispatches', count(*) FROM execution_start_dispatch
UNION ALL SELECT 'run attempts', count(*) FROM execution_attempts
UNION ALL SELECT 'attempt reconciliations', count(*) FROM execution_attempt_reconciliations
UNION ALL SELECT 'model usage', count(*) FROM execution_model_usage
UNION ALL SELECT 'tool approvals', count(*) FROM worker_text_tool_approvals
UNION ALL SELECT 'tool effects', count(*) FROM text_tool_effects
UNION ALL SELECT 'memory versions', count(*) FROM memory_entry_versions
UNION ALL SELECT 'knowledge versions', count(*) FROM knowledge_document_versions
UNION ALL SELECT 'skill versions', count(*) FROM workspace_skill_versions
UNION ALL SELECT 'skill assignments', count(*) FROM agent_skill_assignments
ORDER BY 1;
SELECT 'runs', status, count(*) FROM execution_runs GROUP BY status ORDER BY status;
SELECT 'budget reservations', status, count(*), sum(reserved_microusd), sum(actual_microusd)
FROM execution_budget_reservations GROUP BY status ORDER BY status;

-- The restored database must preserve row contents even if aggregate counts match.
-- Return only digests so the comparison does not write business data to a diff file.
SELECT 'run fingerprint', md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(r)::text) AS digest FROM execution_runs r) digests;
SELECT 'attempt fingerprint', md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(a)::text) AS digest FROM execution_attempts a) digests;
SELECT 'reconciliation fingerprint',
       md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(r)::text) AS digest FROM execution_attempt_reconciliations r) digests;
SELECT 'budget reservation fingerprint',
       md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(b)::text) AS digest FROM execution_budget_reservations b) digests;
SELECT 'start dispatch fingerprint',
       md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(d)::text) AS digest FROM execution_start_dispatch d) digests;
SELECT 'model usage fingerprint',
       md5(coalesce(string_agg(digest, '' ORDER BY digest COLLATE "C"), ''))
FROM (SELECT md5(row_to_json(u)::text) AS digest FROM execution_model_usage u) digests;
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
  echo 'Restored migration history, record counts, budget totals or row fingerprints differ.' >&2
  exit 1
fi
echo 'Restored PostgreSQL migration history, record counts, budget totals and row fingerprints match.'
