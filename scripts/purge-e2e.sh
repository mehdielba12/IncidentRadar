#!/usr/bin/env bash
# Removes what the automated tests leave in a local stack: the organizations the end-to-end tests sign up, the people
# and services they create in the demo organization (e2e-…, and the loadtest/restart-check/notif-… services of the
# scripts), with everything attached to them. The demo services, the demo accounts and other organizations stay.
# Usage: scripts/purge-e2e.sh          shows what would be removed
#        scripts/purge-e2e.sh --yes    removes it (one transaction)
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
set -a; . ./.env; set +a

psql() { docker compose exec -T db psql -U "$POSTGRES_USER" -d incidentradar -v ON_ERROR_STOP=1 "$@"; }

SELECTION="
CREATE TEMP TABLE gone_orgs AS SELECT id FROM organizations
    WHERE id <> 1 AND (name LIKE 'Équipe E2E %' OR name LIKE 'Équipe renommée %' OR name LIKE 'Ops E2E %');
CREATE TEMP TABLE gone_users AS SELECT id FROM users
    WHERE organization_id IN (SELECT id FROM gone_orgs) OR email LIKE 'e2e-%@example.com';
CREATE TEMP TABLE gone AS SELECT id FROM services
    WHERE organization_id IN (SELECT id FROM gone_orgs)
       OR name LIKE 'e2e-%' OR name LIKE 'notif-%' OR name IN ('loadtest', 'restart-check');
CREATE TEMP TABLE gone_incidents AS SELECT id FROM incidents WHERE service_id IN (SELECT id FROM gone);
CREATE TEMP TABLE gone_boards AS SELECT id FROM dashboards
    WHERE organization_id IN (SELECT id FROM gone_orgs) OR name LIKE 'Tableau E2E %' OR name LIKE 'Accessibilité %';"

psql -q <<SQL
$SELECTION
SELECT (SELECT count(*) FROM gone_orgs) AS organizations, (SELECT count(*) FROM gone_users) AS users,
       (SELECT count(*) FROM gone) AS services, (SELECT count(*) FROM gone_incidents) AS incidents,
       (SELECT count(*) FROM gone_boards) AS dashboards;
SQL

if [[ "${1:-}" != "--yes" ]]; then
  echo "Nothing removed. Run again with --yes to remove the rows counted above."
  exit 0
fi

psql -q <<SQL
BEGIN;
$SELECTION
-- Incidents of the removed services, and what hangs on them.
DELETE FROM incident_events WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM notification_outbox WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM incident_messages WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM status_updates WHERE incident_id IN (SELECT id FROM gone_incidents);
DELETE FROM incidents WHERE id IN (SELECT id FROM gone_incidents);
-- What the removed people did on incidents that stay.
UPDATE incident_events SET author_id = NULL WHERE author_id IN (SELECT id FROM gone_users);
DELETE FROM incident_messages WHERE author_id IN (SELECT id FROM gone_users);
DELETE FROM status_updates WHERE author_id IN (SELECT id FROM gone_users);
UPDATE incidents SET assignee_id = NULL WHERE assignee_id IN (SELECT id FROM gone_users);
UPDATE incidents SET commander_id = NULL WHERE commander_id IN (SELECT id FROM gone_users);
UPDATE incidents SET comms_id = NULL WHERE comms_id IN (SELECT id FROM gone_users);
UPDATE incidents SET resolved_by = NULL WHERE resolved_by IN (SELECT id FROM gone_users);
-- The removed services' data.
DELETE FROM log_events WHERE service_id IN (SELECT id FROM gone);
DELETE FROM error_groups WHERE service_id IN (SELECT id FROM gone);
DELETE FROM uptime_results WHERE check_id IN (SELECT id FROM uptime_checks
    WHERE service_id IN (SELECT id FROM gone) OR organization_id IN (SELECT id FROM gone_orgs));
DELETE FROM uptime_checks WHERE service_id IN (SELECT id FROM gone) OR organization_id IN (SELECT id FROM gone_orgs);
DELETE FROM request_metrics WHERE service_id IN (SELECT id FROM gone);
DELETE FROM request_minutes WHERE service_id IN (SELECT id FROM gone);
DELETE FROM service_calls WHERE caller_id IN (SELECT id FROM gone) OR callee_id IN (SELECT id FROM gone);
DELETE FROM heartbeats WHERE service_id IN (SELECT id FROM gone);
DELETE FROM deployments WHERE service_id IN (SELECT id FROM gone);
DELETE FROM metric_points WHERE service_id IN (SELECT id FROM gone);
DELETE FROM metric_definitions WHERE service_id IN (SELECT id FROM gone);
DELETE FROM slos WHERE service_id IN (SELECT id FROM gone);
DELETE FROM ingestion_keys WHERE service_id IN (SELECT id FROM gone);
DELETE FROM silences WHERE service_id IN (SELECT id FROM gone) OR organization_id IN (SELECT id FROM gone_orgs)
    OR created_by IN (SELECT id FROM gone_users);
-- Rules: those of the removed organizations, and custom rules aimed at removed services only.
DELETE FROM alert_rules r WHERE (r.organization_id IN (SELECT id FROM gone_orgs) OR r.service_id IN (SELECT id FROM gone))
    AND NOT EXISTS (SELECT 1 FROM incidents i WHERE i.rule_id = r.id);
UPDATE alert_rules SET service_id = NULL, enabled = FALSE, archived = TRUE WHERE service_id IN (SELECT id FROM gone);
DELETE FROM services WHERE id IN (SELECT id FROM gone);
-- The removed people and organizations.
DELETE FROM dashboards WHERE id IN (SELECT id FROM gone_boards);
UPDATE dashboards SET created_by = NULL WHERE created_by IN (SELECT id FROM gone_users);
DELETE FROM api_keys WHERE organization_id IN (SELECT id FROM gone_orgs) OR created_by IN (SELECT id FROM gone_users);
DELETE FROM invitations WHERE organization_id IN (SELECT id FROM gone_orgs) OR invited_by IN (SELECT id FROM gone_users);
DELETE FROM oncall_members WHERE organization_id IN (SELECT id FROM gone_orgs) OR user_id IN (SELECT id FROM gone_users);
DELETE FROM user_identities WHERE user_id IN (SELECT id FROM gone_users);
DELETE FROM audit_log WHERE organization_id IN (SELECT id FROM gone_orgs);
DELETE FROM weekly_reports WHERE organization_id IN (SELECT id FROM gone_orgs);
DELETE FROM users WHERE id IN (SELECT id FROM gone_users);
DELETE FROM organizations WHERE id IN (SELECT id FROM gone_orgs);
COMMIT;
SQL
echo "Removed."
