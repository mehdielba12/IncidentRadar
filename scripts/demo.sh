#!/usr/bin/env bash
# Guided demo for the video (docs/scenario-video.md): a release breaks the catalogue, IncidentRadar
# detects it on the catalogue and on commandes which calls it, the map and the replay show the spread,
# the incident is investigated, resolved, and its post-mortem drafted. Press Enter at each step.
# Usage: scripts/demo.sh   (stack started with docker compose up -d)
source "$(dirname "$0")/lib.sh"

CHAOS=${CHAOS:-http://localhost:8081/admin/chaos}
pause() { echo; read -r -p "▶ $1 [Entrée]" _; }

echo "== Preparation (not filmed)"
curl -sf -X DELETE "$CHAOS" >/dev/null
resolve_open_incidents catalogue
resolve_open_incidents commandes
docker compose up -d catalogue >/dev/null 2>&1 # back to the current version
echo "  waiting 130 s so the dashboard shows normal traffic only…"
sleep 130
# Errors still in the rule window during the wait may have reopened incidents: close them too.
resolve_open_incidents catalogue
resolve_open_incidents commandes

pause "1. Ouvrez http://localhost:3000 : tout est vert. Prêt à déployer la version 1.4.0 du catalogue ?"
CATALOGUE_VERSION=1.4.0 docker compose up -d catalogue >/dev/null 2>&1
echo "  catalogue 1.4.0 deployed (deployment event recorded at startup)"
sleep 15

pause "2. La version 1.4.0 contient un bug : 30 % des requêtes vont échouer. On lance ?"
start=$(date +%s)
curl -sf -X PUT "$CHAOS" -H 'Content-Type: application/json' -d '{"errorRate":0.3,"extraLatencyMs":0}' >/dev/null
echo "  failures injected; waiting for IncidentRadar…"
id=$(wait_for_incident catalogue HIGH_ERROR_RATE 120 "$start") || {
  curl -sf -X DELETE "$CHAOS" >/dev/null
  echo "  no incident after 120 s"
  exit 1
}
echo "  ✔ incident #$id opened $(since "$start") s after the failure (a notification appears in the UI)"
caller=$(wait_for_incident commandes HIGH_ERROR_RATE 60 "$start") &&
  echo "  ✔ incident #$caller opened on commandes, which calls the catalogue"

pause "3. Montrez la carte (/map) : la flèche commandes → catalogue est rouge. Puis Incidents : les deux sont groupés, origine catalogue. Continuer ?"
echo "  open http://localhost:3000/incidents/$id : origine, replay ▶ (×4), indice temporel 1.4.0, logs"

pause "4. Page de l'incident #$id montrée (replay, indice 1.4.0). Corriger (rollback) ?"
curl -sf -X DELETE "$CHAOS" >/dev/null
docker compose up -d catalogue >/dev/null 2>&1
echo "  rollback done: catalogue back to the previous version, errors stopped"

pause "5. Dans l'interface : Prendre en charge, commenter, Marquer comme résolu (note : « Rollback en 1.3.x »). Fait ?"
echo "  post-mortem: http://localhost:3000/incidents/$id/postmortem"
echo "  error budget: http://localhost:3000/slo"

pause "6. Montrez le post-mortem, puis la page SLO (budget consommé par la panne). Fin de la démo ?"
echo "  Demo finished."
