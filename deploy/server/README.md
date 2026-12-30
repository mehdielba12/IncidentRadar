# Déploiement serveur (Oracle Cloud ARM, gratuit)

- `compose.yml` : services de IncidentRadar sur le serveur, images tirées de GHCR, sans port public.
- `server.env.example` : modèle de `/opt/apps/env/incidentradar.env` (les secrets sont générés par `bootstrap.sh`).
- `../../.github/workflows/deploy-server.yml` : build arm64 puis mise à jour du serveur par SSH après une CI verte.

Le HTTPS est assuré par le Caddy partagé du serveur (réseau Docker `edge`).
Procédure complète : guide `GUIDE.md` fourni avec `bootstrap.sh`.

Installation automatique des deux projets (IncidentRadar et TalentFlow) sur une machine Ubuntu 24.04 ARM neuve,
sans secret SSH dans GitHub : le serveur va chercher lui-même les nouvelles versions de `main`.

```bash
curl -fsSL https://raw.githubusercontent.com/mehdielba12/IncidentRadar/main/deploy/server/installer.sh -o installer.sh
sudo bash installer.sh
```

Commande manuelle sur le serveur :

```bash
cd /opt/apps/incidentradar
docker compose -f deploy/server/compose.yml --env-file /opt/apps/env/incidentradar.env pull
docker compose -f deploy/server/compose.yml --env-file /opt/apps/env/incidentradar.env up -d
```
