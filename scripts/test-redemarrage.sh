#!/usr/bin/env bash
# Acceptance criterion 09: accepted data survives a restart of the database, the API and the worker.
# Also checks that ingestion stays idempotent afterwards (the same batch is not stored twice).
# Usage: scripts/test-redemarrage.sh   (stack started with docker compose up -d)
source "$(dirname "$0")/lib.sh"

echo "== Sending 100 events to a dedicated service"
api -X POST "$API/api/services" -d '{"name":"restart-check","environment":"STAGING"}' >/dev/null || true
service_id=$(api "$API/api/services" | json "next(s['id'] for s in d if s['name'] == 'restart-check')")
key=$(api -X POST "$API/api/services/$service_id/keys" | json 'd["key"]')

now=$(date -u +%Y-%m-%dT%H:%M:%SZ)
batch=$("$PY" -c "
import json, uuid
events = [{'type': 'log', 'eventId': str(uuid.uuid4()), 'timestamp': '$now', 'level': 'INFO', 'message': f'restart check {i}'}
          for i in range(100)]
print(json.dumps({'events': events}))")
send() { curl -sf -X POST "$API/api/ingest/batch" -H 'Content-Type: application/json' -H "X-Ingestion-Key: $key" -d "$batch"; }
echo "  first send:  $(send)"

count() {
  docker compose exec -T db psql -U "${POSTGRES_USER:-incidentradar}" -d incidentradar -At \
    -c "SELECT count(*) FROM log_events WHERE service_id = $service_id AND ts = '$now'"
}
before=$(count)
echo "  rows stored: $before"

echo "== Restarting db, api and worker"
docker compose restart db api worker >/dev/null
sleep 5
until docker compose ps api --format '{{.Status}}' | grep -q '(healthy)'; do sleep 2; done
after=$(count)
echo "  rows after restart: $after"

# The access token is still valid: tokens are stateless and their version lives in the database.
echo "  same batch sent again: $(send)"
again=$(count)

if [ "$before" = 100 ] && [ "$after" = 100 ] && [ "$again" = 100 ]; then
  echo "PASS: 100 events before, 100 after the restart, still 100 after resending the batch"
else
  echo "FAIL: before=$before after=$after after-resend=$again"
  exit 1
fi
