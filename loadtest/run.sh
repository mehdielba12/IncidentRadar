#!/usr/bin/env bash
# Runs the k6 ingestion load test against the Docker Compose stack and records:
#   - the k6 summary (throughput, errors, response times),
#   - CPU and memory of every container, sampled every 10 s (docker stats),
#   - the collection delay measured in PostgreSQL (received_at - event timestamp).
#
# Usage: loadtest/run.sh <name> <batches/s> <events/batch> <duration>
#   loadtest/run.sh nominal 10 5 10m     # 50 events/s for 10 minutes (specification target)
#   loadtest/run.sh stress 50 10 2m      # 500 events/s for 2 minutes
set -euo pipefail
cd "$(dirname "$0")/.."

name=${1:?name}; rate=${2:?batches per second}; events=${3:?events per batch}; duration=${4:?duration}
out="loadtest/results/$name"
mkdir -p "$out"
set -a; . ./.env; set +a

start=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "time,container,cpu,memory" > "$out/docker-stats.csv"
( while true; do
    docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' \
      | sed "s/^/$(date -u +%H:%M:%S),/" >> "$out/docker-stats.csv"
    sleep 10
  done ) &
sampler=$!
trap 'kill $sampler 2>/dev/null || true' EXIT

docker run --rm -i --network incidentradar_default \
  -e ADMIN_EMAIL="$BOOTSTRAP_ADMIN_EMAIL" -e ADMIN_PASSWORD="$BOOTSTRAP_ADMIN_PASSWORD" \
  -e RATE="$rate" -e EVENTS="$events" -e DURATION="$duration" \
  grafana/k6:1.3.0 run --quiet - < loadtest/ingest-load.js | tee "$out/k6-summary.txt"

kill $sampler 2>/dev/null || true
end=$(date -u +%Y-%m-%dT%H:%M:%SZ)

# Collection delay: from the moment the event was created to the moment PostgreSQL stored it.
docker compose exec -T db psql -U "${POSTGRES_USER:-incidentradar}" -d incidentradar -At -F ' | ' -c "
  WITH e AS (
    SELECT received_at - ts AS delay FROM request_metrics r JOIN services s ON s.id = r.service_id
    WHERE s.name = 'loadtest' AND r.received_at BETWEEN '$start' AND '$end'
    UNION ALL
    SELECT received_at - ts FROM log_events l JOIN services s ON s.id = l.service_id
    WHERE s.name = 'loadtest' AND l.received_at BETWEEN '$start' AND '$end')
  SELECT 'events stored', count(*)::text FROM e
  UNION ALL SELECT 'delay p50 (ms)', round(extract(epoch FROM percentile_cont(0.5) WITHIN GROUP (ORDER BY delay)) * 1000)::text FROM e
  UNION ALL SELECT 'delay p95 (ms)', round(extract(epoch FROM percentile_cont(0.95) WITHIN GROUP (ORDER BY delay)) * 1000)::text FROM e
  UNION ALL SELECT 'delay p99 (ms)', round(extract(epoch FROM percentile_cont(0.99) WITHIN GROUP (ORDER BY delay)) * 1000)::text FROM e
  UNION ALL SELECT 'delay max (ms)', round(extract(epoch FROM max(delay)) * 1000)::text FROM e;
" | tee "$out/collection-delay.txt"

# Peak CPU and memory per container during the run.
py=$(python3 -c 1 2>/dev/null && echo python3 || echo python)
"$py" loadtest/resources.py "$out/docker-stats.csv" | tee "$out/resources.txt"

echo "Results in $out (window $start → $end)"
