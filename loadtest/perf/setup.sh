#!/usr/bin/env bash
# Builds an isolated platform filled with 7 days of realistic data (≈ 28 million requests), to measure
# the read queries and the worker jobs at full retention. Nothing touches the Docker Compose stack.
#
#   loadtest/perf/setup.sh            # database + API + worker on a separate network, then the data
#   loadtest/perf/measure.sh          # times every read endpoint (see that script)
#   loadtest/perf/setup.sh delete     # removes the containers
#
# Requires the images built by `docker compose build`. Takes 15 to 30 minutes, mostly inserting rows.
set -euo pipefail
cd "$(dirname "$0")"

NET=irperf
DAYS=${DAYS:-7}
SECRETS=.secrets.env

if [ "${1:-}" = "delete" ]; then
  docker rm -f irperf-worker irperf-api irperf-db >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
  exit 0
fi

if [ ! -f "$SECRETS" ]; then
  {
    echo "DB_PASSWORD=$(openssl rand -hex 16)"
    echo "JWT_SECRET=$(openssl rand -hex 32)"
    echo "ADMIN_PASSWORD=$(openssl rand -hex 12)"
  } > "$SECRETS"
fi
set -a; . "./$SECRETS"; set +a
ADMIN_EMAIL=perf@incidentradar.local
psql() { docker exec -i irperf-db psql -U incidentradar -d incidentradar -v ON_ERROR_STOP=1 "$@"; }

echo "== Database (PostgreSQL 17, default settings)"
docker network create "$NET" >/dev/null 2>&1 || true
docker run -d --name irperf-db --network "$NET" -p 127.0.0.1:5434:5432 --shm-size=256m \
  -e POSTGRES_USER=incidentradar -e POSTGRES_PASSWORD="$DB_PASSWORD" -e POSTGRES_DB=incidentradar \
  postgres:17-alpine >/dev/null
until docker exec irperf-db pg_isready -U incidentradar >/dev/null 2>&1; do sleep 1; done

echo "== API (applies the migrations)"
common=(--network "$NET" -e DATABASE_URL=jdbc:postgresql://irperf-db:5432/incidentradar
  -e DATABASE_USER=incidentradar -e DATABASE_PASSWORD="$DB_PASSWORD")
docker run -d --name irperf-api "${common[@]}" -p 127.0.0.1:8090:8080 \
  -e JWT_SECRET="$JWT_SECRET" -e BOOTSTRAP_ADMIN_EMAIL="$ADMIN_EMAIL" -e BOOTSTRAP_ADMIN_PASSWORD="$ADMIN_PASSWORD" \
  -e MANAGEMENT_PORT=9090 incidentradar-api:latest >/dev/null
until curl -sf -o /dev/null localhost:8090/api/demo; do sleep 2; done

echo "== Services and objectives"
psql <<'SQL' >/dev/null
INSERT INTO services (name, environment) SELECT unnest(ARRAY['gateway', 'commandes', 'catalogue', 'paiements',
  'panier', 'stock', 'recherche', 'comptes', 'notifications', 'livraison']), 'PRODUCTION';
INSERT INTO slos (service_id, objective) SELECT id, 0.995 FROM services
WHERE name IN ('gateway', 'commandes', 'catalogue', 'paiements', 'panier');
INSERT INTO deployments (service_id, event_id, ts, version, description)
SELECT id, gen_random_uuid(), now() - interval '1 day 6 hours 5 minutes', '2.4.0', 'Release'
FROM services WHERE name = 'catalogue';
SQL

echo "== $DAYS days of traffic"
for day in $(seq 0 $((DAYS - 1))); do
  start=$(date +%s)
  psql -q -v day="$day" < seed-day.sql
  echo "  day $day: $(( $(date +%s) - start )) s"
done

echo "== Incidents of the injected failure (day 1)"
psql <<'SQL' >/dev/null
INSERT INTO incidents (service_id, rule_id, title, status, severity, first_detected_at, last_detected_at,
                       detection_count, condition_active, trigger_values, resolved_at)
SELECT s.id, r.id, 'Taux d''erreurs 5xx élevé sur ' || s.name, 'RESOLVED', 'CRITICAL',
       date_trunc('second', now()) - interval '1 day 6 hours' + make_interval(secs => o.lag),
       date_trunc('second', now()) - interval '1 day 5 hours 40 minutes', 100, FALSE,
       '{"errorRate": 0.4, "requests": 1200, "errors": 480, "threshold": 0.05}',
       date_trunc('second', now()) - interval '1 day 5 hours 30 minutes'
FROM (VALUES ('catalogue', 20), ('commandes', 30), ('gateway', 40)) AS o(name, lag)
JOIN services s ON s.name = o.name
CROSS JOIN alert_rules r WHERE r.type = 'HIGH_ERROR_RATE';
SQL

echo "== Rollups older than raw data (days $DAYS to 34), as if the worker had been running for 5 weeks"
psql <<SQL >/dev/null
INSERT INTO request_minutes (service_id, minute, requests, errors, p95_ms)
SELECT s.id, m, 60 * c.per_second, CASE WHEN random() < 0.02 THEN 3 ELSE 0 END, 50
FROM generate_series(date_trunc('minute', now()) - interval '35 days',
                     date_trunc('minute', now()) - interval '$DAYS days', interval '1 minute') AS m
CROSS JOIN (VALUES ('gateway', 10), ('commandes', 5), ('catalogue', 5), ('paiements', 2), ('panier', 8),
                   ('stock', 4), ('recherche', 6), ('comptes', 3), ('notifications', 2), ('livraison', 1)) AS c(name, per_second)
JOIN services s ON s.name = c.name;
SQL
psql -c "VACUUM ANALYZE" >/dev/null

echo "== Worker (rolls up the $DAYS days of raw requests on its first run)"
docker run -d --name irperf-worker "${common[@]}" incidentradar-worker:latest >/dev/null

psql -c "SELECT relname AS table, n_live_tup AS rows, pg_size_pretty(pg_total_relation_size(relid)) AS size
         FROM pg_stat_user_tables ORDER BY pg_total_relation_size(relid) DESC LIMIT 8"
echo "API: http://localhost:8090 — admin $ADMIN_EMAIL, password in loadtest/perf/$SECRETS"
