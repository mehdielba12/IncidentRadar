#!/usr/bin/env bash
# Failure scenarios on the demo shop, with the measured detection time of each rule.
#   1. 30 % of catalogue requests fail      → "Erreurs élevées"
#   2. every catalogue request takes +1.5 s → "Latence élevée"
#   3. the catalogue stops                  → "Service silencieux"
# Usage: scripts/scenario-panne.sh   (stack started with docker compose up -d)
source "$(dirname "$0")/lib.sh"

CHAOS=${CHAOS:-http://localhost:8081/admin/chaos}

echo "== Preparation"
curl -sf -X DELETE "$CHAOS" >/dev/null
resolve_open_incidents catalogue
resolve_open_incidents commandes
echo "  waiting 130 s so the 2-minute rule windows contain only normal traffic…"
sleep 130

scenario() {
  local title=$1 rule=$2 settings=$3 start id
  echo "== $title"
  start=$(date +%s)
  curl -sf -X PUT "$CHAOS" -H 'Content-Type: application/json' -d "$settings" >/dev/null
  if id=$(wait_for_incident catalogue "$rule" 180 "$start"); then
    echo "  incident #$id opened $(since "$start") s after the failure started"
  else
    echo "  NO incident after 180 s"
  fi
  curl -sf -X DELETE "$CHAOS" >/dev/null
  [ -n "${id:-}" ] && api -X POST "$API/api/incidents/$id/status" \
    -d '{"status":"RESOLVED","comment":"End of scenario"}' >/dev/null
  resolve_open_incidents commandes >/dev/null
  echo "  back to normal; waiting 130 s for the windows to clear…"
  sleep 130
}

scenario "Scenario 1: 30 % of 5xx on the catalogue" HIGH_ERROR_RATE '{"errorRate":0.3,"extraLatencyMs":0}'
scenario "Scenario 2: +1.5 s latency on the catalogue" HIGH_LATENCY '{"errorRate":0,"extraLatencyMs":1500}'

echo "== Scenario 3: the catalogue stops"
start=$(date +%s)
docker compose stop catalogue >/dev/null
if id=$(wait_for_incident catalogue SILENT_SERVICE 180 "$start"); then
  echo "  incident #$id opened $(since "$start") s after the stop (rule: 60 s without heartbeat)"
else
  echo "  NO incident after 180 s"
fi
docker compose start catalogue >/dev/null
echo "  catalogue restarted"
