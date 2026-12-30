#!/bin/bash
# Installation automatique du serveur portfolio (IncidentRadar + TalentFlow).
# Machine prévue : Oracle Cloud VM.Standard.A1.Flex (2 OCPU, 12 Go) avec Canonical Ubuntu 24.04.
# Deux façons de l'utiliser :
#   - à la création de la machine, comme "Initialization script" ;
#   - sur une machine existante : sudo bash installer.sh
#
# - Aucun secret dans ce fichier : les mots de passe sont créés sur le serveur, dans /opt/apps/env (root seul).
# - Aucun accès SSH donné à GitHub : le serveur vérifie lui-même toutes les 10 minutes s'il y a
#   une nouvelle version de "main" dont les images sont prêtes.
# - Peut être relancé sans danger : les secrets et les données existants sont gardés.
# Journal : /var/log/portfolio-setup.log
set -euo pipefail

# Adresses publiques. Vide = adresse gratuite sslip.io calculée à partir de l'IP du serveur.
INCIDENTRADAR_DOMAIN="${INCIDENTRADAR_DOMAIN:-}"
TALENTFLOW_DOMAIN="${TALENTFLOW_DOMAIN:-}"

GITHUB_USER=mehdielba12
ROOT="${ROOT:-/opt/apps}"
SYSTEMD="${SYSTEMD:-/etc/systemd/system}"
interactive=""; [ -t 0 ] && interactive=1
stop() { echo "ARRÊT : $1" >&2; exit 1; }
[ "$(id -u)" = 0 ] || stop "lance la commande avec sudo."
command -v apt-get >/dev/null || stop "cette machine n'est pas sous Ubuntu. Recrée-la avec l'image Canonical Ubuntu 24.04."
[ "$(uname -m)" = aarch64 ] || stop "processeur $(uname -m). Il faut une machine Ampere (VM.Standard.A1.Flex), car les images sont faites pour ARM."
mem=$(awk '/MemTotal/{print int($2/1024)}' "${MEMINFO:-/proc/meminfo}")
[ "$mem" -ge 7500 ] || stop "$mem Mo de mémoire. Il en faut au moins 8 Go, et 12 Go de préférence."
[ ! -e "$ROOT/edge/compose.yml" ] || [ -e "$ROOT/update.sh" ] || stop "une autre installation existe déjà dans $ROOT. Rien n'a été modifié."
exec > >(tee -a "${LOG:-/var/log/portfolio-setup.log}") 2>&1
echo "== $(date -u +%FT%TZ) installation"

# 1. Pare-feu de l'image Oracle : ouvre 80 et 443 (avant Docker, pour ne pas figer ses règles).
if ! iptables -C INPUT -p tcp -m multiport --dports 80,443 -j ACCEPT 2>/dev/null; then
  iptables -I INPUT 1 -p tcp -m multiport --dports 80,443 -j ACCEPT
  if command -v netfilter-persistent >/dev/null; then netfilter-persistent save; fi
fi

# 2. Docker et Git, depuis les dépôts officiels d'Ubuntu.
export DEBIAN_FRONTEND=noninteractive
apt-get -o DPkg::Lock::Timeout=600 update -q
apt-get -o DPkg::Lock::Timeout=600 install -y -q docker.io docker-compose-v2 git curl openssl
systemctl enable --now docker

# 3. Adresses.
umask 077
mkdir -p "$ROOT/env" "$ROOT/edge" "$ROOT/state"
if [ ! -s "$ROOT/env/edge.env" ]; then
  if [ -z "$INCIDENTRADAR_DOMAIN" ] || [ -z "$TALENTFLOW_DOMAIN" ]; then
    ip=$(curl -4 --fail --silent --show-error --retry 10 --retry-delay 5 --retry-all-errors https://checkip.amazonaws.com | tr -d '[:space:]')
    [[ "$ip" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "IP publique introuvable"; exit 1; }
    INCIDENTRADAR_DOMAIN="${INCIDENTRADAR_DOMAIN:-incidentradar.${ip//./-}.sslip.io}"
    TALENTFLOW_DOMAIN="${TALENTFLOW_DOMAIN:-talentflow.${ip//./-}.sslip.io}"
  fi
  printf 'INCIDENTRADAR_DOMAIN=%s\nTALENTFLOW_DOMAIN=%s\n' "$INCIDENTRADAR_DOMAIN" "$TALENTFLOW_DOMAIN" > "$ROOT/env/edge.env"
fi
. "$ROOT/env/edge.env"

# 4. Secrets, créés une seule fois.
hex() { openssl rand -hex "$1"; }
key() { echo "ir_$(openssl rand -hex 4)_$(openssl rand -hex 20)"; }
if [ ! -s "$ROOT/env/incidentradar.env" ]; then
  cat > "$ROOT/env/incidentradar.env.new" <<ENV
IMAGE_PREFIX=ghcr.io/$GITHUB_USER/incidentradar-app
DOMAIN=$INCIDENTRADAR_DOMAIN
POSTGRES_PASSWORD=$(hex 32)
JWT_SECRET=$(hex 48)
BOOTSTRAP_ADMIN_EMAIL=admin@incidentradar.local
BOOTSTRAP_ADMIN_PASSWORD=$(hex 12)
CATALOGUE_INGESTION_KEY=$(key)
COMMANDES_INGESTION_KEY=$(key)
DEMO_MODE=true
SIGNUP_ENABLED=false
SMTP_HOST=
ENV
  mv "$ROOT/env/incidentradar.env.new" "$ROOT/env/incidentradar.env"
fi
if [ ! -s "$ROOT/env/talentflow.env" ]; then
  # SMTP_HOST est obligatoire : "localhost" = aucun email envoyé tant que Brevo n'est pas configuré.
  cat > "$ROOT/env/talentflow.env.new" <<ENV
IMAGE_PREFIX=ghcr.io/$GITHUB_USER/talentflow
DOMAIN=$TALENTFLOW_DOMAIN
DB_PASSWORD=$(hex 32)
STORAGE_SECRET=$(hex 32)
REDIS_PASSWORD=$(hex 32)
ADMIN_EMAIL=admin@talentflow.test
ADMIN_PASSWORD=$(hex 12)
ADMIN_NAME=Responsable
COMPANY_SLUG=demo
COMPANY_NAME=TalentFlow Demo
DEMO_MODE=true
SMTP_HOST=localhost
SMTP_PORT=25
SMTP_STARTTLS=false
MAIL_FROM=no-reply@talentflow.test
ENV
  mv "$ROOT/env/talentflow.env.new" "$ROOT/env/talentflow.env"
fi

# 5. HTTPS partagé (Caddy obtient et renouvelle les certificats).
docker network inspect edge >/dev/null 2>&1 || docker network create edge
cat > "$ROOT/edge/Caddyfile" <<'CADDY'
{$INCIDENTRADAR_DOMAIN} {
	encode zstd gzip
	header Strict-Transport-Security "max-age=31536000"
	reverse_proxy incidentradar-web:8080
}
{$TALENTFLOW_DOMAIN} {
	encode zstd gzip
	header Strict-Transport-Security "max-age=31536000"
	reverse_proxy talentflow-web:80
}
CADDY
cat > "$ROOT/edge/compose.yml" <<'YAML'
name: edge
services:
  caddy:
    image: caddy:2-alpine
    restart: unless-stopped
    ports: ["80:80", "443:443"]
    environment:
      INCIDENTRADAR_DOMAIN: ${INCIDENTRADAR_DOMAIN:?}
      TALENTFLOW_DOMAIN: ${TALENTFLOW_DOMAIN:?}
    volumes: ["./Caddyfile:/etc/caddy/Caddyfile:ro", "data:/data", "config:/config"]
    networks: [edge]
    mem_limit: 128m
networks:
  edge: {external: true}
volumes: {data: {}, config: {}}
YAML

# 6. Mise à jour : installe la dernière version de main dès que ses images existent.
cat > "$ROOT/update.sh" <<'UPDATE'
#!/bin/bash
set -uo pipefail
ROOT="${ROOT:-/opt/apps}"
exec 9>"$ROOT/state/lock"; flock -n 9 || exit 0
docker compose -f "$ROOT/edge/compose.yml" --env-file "$ROOT/env/edge.env" up -d || echo "edge : échec"
failed=0
for pair in incidentradar:IncidentRadar talentflow:TalentFlow; do
  app=${pair%%:*}; repo=${pair##*:}; dir="$ROOT/$app"
  [ -d "$dir/.git" ] || git clone --quiet "https://github.com/mehdielba12/$repo" "$dir" || { failed=1; continue; }
  git -C "$dir" fetch --quiet origin main || { failed=1; continue; }
  current=$(cat "$ROOT/state/$app" 2>/dev/null || true)
  # Premier démarrage : prend la version la plus récente dont les images existent déjà.
  # Ensuite : seulement la toute dernière, jamais un retour en arrière.
  depth=1; [ -n "$current" ] || depth=10
  online=""
  for sha in $(git -C "$dir" rev-list --first-parent -n "$depth" origin/main); do
    [ "$current" = "$sha" ] && { online=1; break; }
    # Les fichiers montés dans les conteneurs doivent être lisibles par leurs utilisateurs.
    (umask 022; git -C "$dir" checkout --quiet --force --detach "$sha") || break
    chmod -R go+rX "$dir/deploy"
    chmod go+x "$ROOT" "$dir"
    export TAG="$sha"
    # Le nom des images suit celui indiqué dans le dépôt, même s'il change un jour.
    prefix=$(sed -n 's/^IMAGE_PREFIX=//p' "$dir/deploy/server/server.env.example" | tr -d '\r' | head -1)
    [ -n "$prefix" ] && export IMAGE_PREFIX="$prefix"
    compose=(docker compose -f "$dir/deploy/server/compose.yml" --env-file "$ROOT/env/$app.env")
    "${compose[@]}" pull --quiet || { echo "$app : images de ${sha:0:7} pas encore prêtes"; continue; }
    if "${compose[@]}" up -d --remove-orphans --wait --wait-timeout 900; then
      echo "$sha" > "$ROOT/state/$app"; echo "$app : version ${sha:0:7} en ligne"; online=1
      docker image prune -f >/dev/null
    else
      failed=1; online=1; echo "$app : démarrage incomplet"; "${compose[@]}" ps
    fi
    break
  done
  [ -n "$online" ] || echo "$app : nouvel essai dans 10 minutes"
done
exit $failed
UPDATE
chmod 700 "$ROOT/update.sh"

cat > "$SYSTEMD/portfolio-update.service" <<UNIT
[Unit]
Description=Met a jour IncidentRadar et TalentFlow
Requires=docker.service
After=docker.service network-online.target
[Service]
Type=oneshot
TimeoutStartSec=45min
ExecStart=$ROOT/update.sh
UNIT
cat > "$SYSTEMD/portfolio-update.timer" <<'UNIT'
[Unit]
Description=Verifie les nouvelles versions toutes les 10 minutes
[Timer]
OnBootSec=3min
OnUnitInactiveSec=10min
[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now portfolio-update.timer
echo "IncidentRadar : https://$INCIDENTRADAR_DOMAIN/"
echo "TalentFlow    : https://$TALENTFLOW_DOMAIN/"
if [ -z "$interactive" ]; then
  systemctl start --no-block portfolio-update.service
  echo "== installation terminée, premier démarrage en cours"
  exit 0
fi

# Lancé à la main : attend le résultat et contrôle les deux adresses, certificat compris.
echo "== téléchargement et démarrage des deux sites, environ 5 à 15 minutes..."
systemctl start portfolio-update.service || true
journalctl -u portfolio-update.service -n 30 --no-pager -o cat || true
for domain in "$INCIDENTRADAR_DOMAIN" "$TALENTFLOW_DOMAIN"; do
  if curl --fail --silent --output /dev/null --max-time 15 --retry 12 --retry-delay 10 --retry-all-errors --resolve "$domain:443:127.0.0.1" "https://$domain/"; then
    echo "OK     https://$domain/"
  else
    echo "ÉCHEC  https://$domain/ (vérifie que les ports 80 et 443 sont ouverts dans Oracle Cloud)"
  fi
done
