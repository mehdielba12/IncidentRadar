#!/usr/bin/env bash
# Times every read endpoint of the platform built by setup.sh (7 days of data, worker running).
# Each request is sent 5 times; the median and the worst are reported, in milliseconds.
#
#   loadtest/perf/measure.sh [label]     # writes loadtest/results/perf-<label>.md
set -euo pipefail
cd "$(dirname "$0")"
set -a; . ./.secrets.env; set +a

API=http://127.0.0.1:8090 # not localhost: on Windows it tries IPv6 first, ~200 ms more per request
LABEL=${1:-run}
OUT=../results/perf-$LABEL.md
RUNS=5

# Traffic up to now, so the short periods (15 min, 1 h) are measured on full data.
docker exec -i irperf-db psql -U incidentradar -d incidentradar -q -v ON_ERROR_STOP=1 -v gap=1 < seed-day.sql

login() {
  token=$(curl -sf -H 'Content-Type: application/json' \
    -d "{\"email\":\"perf@incidentradar.local\",\"password\":\"$ADMIN_PASSWORD\"}" "$API/api/auth/login" |
    sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
}
sql() { docker exec irperf-db psql -U incidentradar -d incidentradar -tAc "$1"; }
iso() { date -u -d "$1" +%Y-%m-%dT%H:%M:%SZ; }

catalogue=$(sql "SELECT id FROM services WHERE name = 'catalogue'")
incident=$(sql "SELECT i.id FROM incidents i JOIN services s ON s.id = i.service_id WHERE s.name = 'commandes' LIMIT 1")
request_id=$(sql "SELECT request_id FROM log_events WHERE request_id IS NOT NULL ORDER BY ts DESC LIMIT 1")

time_ms() {
  curl -s -o /dev/null -w '%{http_code} %{time_total}\n' -H "Authorization: Bearer $token" "$API$1"
}

{
  echo "# Read endpoints with 7 days of data ($LABEL)"
  echo
  echo "$(sql "SELECT to_char(count(*), 'FM999G999G999') FROM request_metrics") requests,"\
       "$(sql "SELECT to_char(count(*), 'FM999G999G999') FROM log_events") logs,"\
       "$(sql "SELECT to_char(count(*), 'FM999G999G999') FROM request_minutes") per-minute rollups."
  echo "Each request sent $RUNS times, worker running. Times in ms."
  echo
  echo "| Endpoint | Median | Worst |"
  echo "|----------|-------:|------:|"
} > "$OUT"

ONLY=${ONLY:-.}
measure() {
  local name=$1 path=$2 times=() code
  echo "$name" | grep -Eq "$ONLY" || return 0
  login # a fresh session per endpoint: slow endpoints must not outlive the token
  for _ in $(seq $RUNS); do
    read -r code t < <(time_ms "$path")
    [ "$code" = 200 ] || { echo "  $name: HTTP $code" >&2; return; }
    times+=("$(awk -v t="$t" 'BEGIN { printf "%d", t * 1000 }')")
  done
  sorted=$(printf '%s\n' "${times[@]}" | sort -n)
  median=$(echo "$sorted" | sed -n "$(( (RUNS + 1) / 2 ))p")
  worst=$(echo "$sorted" | tail -1)
  printf '| %s | %s | %s |\n' "$name" "$median" "$worst" | tee -a "$OUT"
}

now=$(date -u +%Y-%m-%dT%H:%M:%SZ)
measure "Dashboard overview, 1 h" "/api/metrics/overview?from=$(iso '-1 hour')&to=$now"
measure "Dashboard overview, 24 h" "/api/metrics/overview?from=$(iso '-24 hours')&to=$now"
measure "Dashboard overview, 7 days" "/api/metrics/overview?from=$(iso '-7 days')&to=$now"
measure "Service chart, 24 h" "/api/metrics/timeseries?serviceId=$catalogue&from=$(iso '-24 hours')&to=$now"
measure "Service chart, 7 days" "/api/metrics/timeseries?serviceId=$catalogue&from=$(iso '-7 days')&to=$now"
measure "Error logs, 24 h" "/api/logs?level=ERROR&from=$(iso '-24 hours')&to=$now"
measure "Log text search, 7 days" "/api/logs?q=timeout&from=$(iso '-7 days')&to=$now"
measure "Logs of one request id" "/api/logs?requestId=$request_id&from=$(iso '-7 days')&to=$now"
measure "Service map, 15 min" "/api/topology?from=$(iso '-15 minutes')&to=$now"
measure "Service map, 1 h" "/api/topology?from=$(iso '-1 hour')&to=$now"
measure "Service map, 24 h" "/api/topology?from=$(iso '-24 hours')&to=$now"
measure "Incident timeline" "/api/incidents/$incident/timeline"
measure "Incident replay" "/api/incidents/$incident/replay"
measure "Incident impact (post-mortem)" "/api/incidents/$incident/impact"
measure "Related incidents" "/api/incidents/$incident/related"
measure "SLOs (28 days)" "/api/slos"
measure "Error budget history (28 days)" "/api/slos/$catalogue/budget"

echo "Written to loadtest/results/perf-$LABEL.md"
