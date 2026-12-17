#!/usr/bin/env bash
# Helpers shared by the scenario scripts. Requires the Docker Compose stack to be running.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
set -a; . ./.env; set +a

API=${API:-http://localhost:8080}
PY=$(python3 -c 1 2>/dev/null && echo python3 || echo python)

json() { "$PY" -c "import sys, json; d = json.load(sys.stdin); print($1)"; }

TOKEN=$(curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$BOOTSTRAP_ADMIN_EMAIL\",\"password\":\"$BOOTSTRAP_ADMIN_PASSWORD\"}" | json 'd["accessToken"]')

api() { curl -sf -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' "$@"; }

# Seconds elapsed since $1 (epoch seconds).
since() { echo $(( $(date +%s) - $1 )); }

# Resolves open incidents of a service so a scenario starts from a clean state.
resolve_open_incidents() {
  local service=$1
  for id in $(api "$API/api/incidents?open=true" | json "' '.join(str(i['id']) for i in d if i['serviceName'] == '$service')"); do
    api -X POST "$API/api/incidents/$id/status" -d '{"status":"RESOLVED","comment":"Closed by the scenario script"}' >/dev/null
    echo "  resolved earlier incident #$id"
  done
}

# Waits until an incident of the given rule is opened for the service after epoch second $4 (default:
# now), and prints its id. Incidents opened earlier are ignored, so leftovers never fake a detection.
wait_for_incident() {
  local service=$1 rule=$2 timeout=${3:-180} after=${4:-$(date +%s)} start
  start=$(date +%s)
  while [ "$(since "$start")" -lt "$timeout" ]; do
    local id
    id=$(api "$API/api/incidents?open=true" | json "next((str(i['id']) for i in d if i['serviceName'] == '$service' and i['ruleType'] == '$rule' and __import__('datetime').datetime.fromisoformat(i['firstDetectedAt'].replace('Z', '+00:00')).timestamp() >= $after), '')")
    if [ -n "$id" ]; then echo "$id"; return 0; fi
    sleep 1
  done
  return 1
}
