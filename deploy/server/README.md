# Déploiement serveur (Oracle Cloud ARM, gratuit)

- `compose.yml` : services de IncidentRadar sur le serveur, images tirées de GHCR, sans port public.
- `server.env.example` : modèle de `/opt/apps/env/incidentradar.env` (les secrets sont générés par `bootstrap.sh`).
- `../../.github/workflows/deploy-server.yml` : build arm64 puis mise à jour du serveur par SSH après une CI verte.

Le HTTPS est assuré par le Caddy partagé du serveur (réseau Docker `edge`).
Procédure complète : guide `GUIDE.md` fourni avec `bootstrap.sh`.

Commande manuelle sur le serveur :

```bash
cd /opt/apps/incidentradar
docker compose -f deploy/server/compose.yml --env-file /opt/apps/env/incidentradar.env pull
docker compose -f deploy/server/compose.yml --env-file /opt/apps/env/incidentradar.env up -d
```
