#!/usr/bin/env bash
# Deploys IncidentRadar to a local Kubernetes cluster (kind) with the Helm chart, then opens a tunnel.
#
#   deploy/kind/deploy.sh          # create the cluster, build and load the images, install the chart
#   deploy/kind/deploy.sh delete   # remove the cluster
#
# Requires: Docker, kind, helm, kubectl. Secrets are generated on each install and kept in
# deploy/kind/.secrets.env (ignored by git).
set -euo pipefail
cd "$(dirname "$0")/../.."

CLUSTER=incidentradar
RELEASE=ir
SECRETS=deploy/kind/.secrets.env

if [ "${1:-}" = "delete" ]; then
  kind delete cluster --name "$CLUSTER"
  exit 0
fi

kind get clusters | grep -qx "$CLUSTER" || kind create cluster --name "$CLUSTER" --wait 120s

echo "== Building and loading the images"
docker compose --env-file .env.example build api worker frontend catalogue commandes
for image in api worker frontend catalogue commandes; do
  kind load docker-image "incidentradar-$image:latest" --name "$CLUSTER"
done

if [ ! -f "$SECRETS" ]; then
  py=$(python3 -c 1 2>/dev/null && echo python3 || echo python)
  "$py" - > "$SECRETS" <<'PY'
import secrets, string
def key():
    alphabet = string.ascii_lowercase + string.digits
    return "ir_" + "".join(secrets.choice(alphabet) for _ in range(8)) + "_" + secrets.token_urlsafe(32)
print(f"JWT_SECRET={secrets.token_urlsafe(48)}")
print(f"ADMIN_PASSWORD={secrets.token_urlsafe(16)}")
print(f"POSTGRES_PASSWORD={secrets.token_urlsafe(18)}")
print(f"CATALOGUE_KEY={key()}")
print(f"COMMANDES_KEY={key()}")
PY
fi
# Browser tests against this cluster: the uptime check targets the frontend service by its cluster name.
grep -q '^E2E_UPTIME_URL=' "$SECRETS" || echo "E2E_UPTIME_URL=http://$RELEASE-frontend/" >> "$SECRETS"
set -a; . "$SECRETS"; set +a

echo "== Installing the chart"
helm upgrade --install "$RELEASE" deploy/helm/incidentradar \
  --set secrets.jwtSecret="$JWT_SECRET" \
  --set secrets.adminPassword="$ADMIN_PASSWORD" \
  --set postgresql.password="$POSTGRES_PASSWORD" \
  --set demo.catalogueKey="$CATALOGUE_KEY" \
  --set demo.commandesKey="$COMMANDES_KEY" \
  --set worker.allowPrivateUptimeTargets=true \
  --wait --timeout 6m

# The image tag stays "latest": restart the pods so they run the images just loaded.
kubectl rollout restart deployment -l app.kubernetes.io/instance="$RELEASE"
kubectl rollout status deployment -l app.kubernetes.io/instance="$RELEASE" --timeout 5m
kubectl get pods -l app.kubernetes.io/instance="$RELEASE"
echo
echo "Dashboard: kubectl port-forward svc/$RELEASE-frontend 3000:80  →  http://localhost:3000"
echo "Login: admin@incidentradar.local / ADMIN_PASSWORD from $SECRETS"
