#!/usr/bin/env bash
# Removes what the end-to-end tests leave in a local stack: the services they create (named e2e-…) with their
# metrics, logs, incidents, checks and errors, and their dashboards. Nothing else is touched.
# Usage: scripts/purge-e2e.sh          shows what would be removed
#        scripts/purge-e2e.sh --yes    removes it (one transaction)
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
set -a; . ./.env; set +a

psql() { docker compose exec -T db psql -U "$POSTGRES_USER" -d incidentradar -v ON_ERROR_STOP=1 "$@"; }

SELECTION="
CREATE TEMP TABLE gone AS SELECT id FROM services WHERE name LIKE 'e2e-%';
CREATE TEMP TABLE gone_incidents AS SELECT id FROM incidents WHERE service_id IN (SELECT id FROM gone);
CREATE TEMP TABLE gone_boards AS SELECT id FROM dashboards
    WHERE name LIKE 'Tableau E2E %' OR name LIKE 'Accessibilité %';"

psql -q <<SQL
$SELECTION
SELECT (SELECT count(*) FROM gone) AS services, (SELECT count(*) FROM gone_incidents) AS incidents,
       (SELECT count(*) FROM gone_boards) AS dashboards;
SQL

if [[ "${1:-}" != "--yes" ]]; then
  echo "Nothing removed. Run again with --yes to remove the rows counted above."
  exit 0
fi

psql -q <<SQL
BEGIN;
$SELECTION
DELETE FROM incident_events WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM notification_outbox WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM incident_messages WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM status_updates WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM incidents WHERE id IN (SELECT id FROM gone_incidents);
DELETE FROM log_events WHERE service_id IN (SELECT id FROM gone);
DELETE FROM error_groups WHERE service_id IN (SELECT id FROM gone);
DELETE FROM uptime_results WHERE check_id IN (SELECT id FROM uptime_checks WHERE service_id IN (SELECT id FROM gone));
DELETE FROM uptime_checks WHERE service_id IN (SELECT id FROM gone);
DELETE FROM request_metrics WHERE service_id IN (SELECT id FROM gone);
DELETE FROM request_minutes WHERE service_id IN (SELECT id FROM gone);
DELETE FROM service_calls WHERE caller_id IN (SELECT id FROM gone) OR callee_id IN (SELECT id FROM gone);
DELETE FROM heartbeats WHERE service_id IN (SELECT id FROM gone);
DELETE FROM deployments WHERE service_id IN (SELECT id FROM gone);
DELETE FROM metric_points WHERE service_id IN (SELECT id FROM gone);
DELETE FROM metric_definitions WHERE service_id IN (SELECT id FROM gone);
DELETE FROM silences WHERE service_id IN (SELECT id FROM gone);
DELETE FROM slos WHERE service_id IN (SELECT id FROM gone);
DELETE FROM ingestion_keys WHERE service_id IN (SELECT id FROM gone);
-- Custom rules aimed at those services only, once no incident refers to them.
DELETE FROM alert_rules r WHERE r.service_id IN (SELECT id FROM gone)
    AND NOT EXISTS (SELECT 1 FROM incidents i WHERE i.rule_id = r.id);
UPDATE alert_rules SET service_id = NULL, enabled = FALSE, archived = TRUE WHERE service_id IN (SELECT id FROM gone);
DELETE FROM services WHERE id IN (SELECT id FROM gone);
DELETE FROM dashboards WHERE id IN (SELECT id FROM gone_boards);
COMMIT;
SQL
echo "Removed."
