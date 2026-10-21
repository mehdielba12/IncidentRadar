# Déploiement sur Azure

L'infrastructure est décrite dans [`main.bicep`](main.bicep) et déployée par le workflow manuel
[`deploy-azure.yml`](../../.github/workflows/deploy-azure.yml).

> **Statut :** le template est compilé et vérifié (`az bicep build`) mais n'a pas encore été déployé :
> le déploiement nécessite votre abonnement Azure. Les étapes ci-dessous sont à faire une fois.

## Architecture déployée

| Ressource | Rôle | Exposition |
|-----------|------|------------|
| Container App `incradar-web` | Frontend (nginx) qui sert l'interface et relaie `/api` vers l'API | **Internet, HTTPS** (certificat géré par Azure) |
| Container App `incradar-api` | API Spring Boot, applique les migrations Flyway au démarrage | Interne à l'environnement |
| Container App `incradar-worker` | Évaluation des règles, rétention | Aucune |
| Container Apps `incradar-catalogue`, `incradar-commandes` | Boutique de démonstration (désactivable : `deployDemo=false`) | Interne |
| Azure Database for PostgreSQL Flexible Server (B1ms) | Base de données, connexions TLS (`sslmode=require`) | Services Azure uniquement |
| Log Analytics | Logs des conteneurs | — |

Les secrets (mot de passe PostgreSQL, secret JWT, clés de collecte) sont stockés comme secrets des
Container Apps, jamais dans les images ni dans le dépôt.

**Coût indicatif :** PostgreSQL B1ms est la seule ressource facturée en continu (environ 15 €/mois) ;
les Container Apps restent en grande partie dans l'offre gratuite. Les crédits **Azure for Students**
couvrent largement une démonstration. Supprimez le groupe de ressources après la démo pour tout arrêter.

## 1. Préparer Azure (une fois)

```bash
az login
az group create --name incidentradar-rg --location francecentral

# Identité utilisée par GitHub Actions (OpenID Connect : aucun mot de passe Azure stocké dans GitHub)
az ad app create --display-name incidentradar-github
# → noter appId (AZURE_CLIENT_ID), puis :
az ad sp create --id <appId>
az role assignment create --assignee <appId> --role Contributor \
  --scope /subscriptions/<subscription-id>/resourceGroups/incidentradar-rg
az ad app federated-credential create --id <appId> --parameters '{
  "name": "github-main", "issuer": "https://token.actions.githubusercontent.com",
  "subject": "repo:<github-user>/IncidentRadar:environment:azure",
  "audiences": ["api://AzureADTokenExchange"] }'
```

## 2. Configurer le dépôt GitHub

Dans **Settings → Environments**, créer l'environnement `azure`, puis :

| Type | Nom | Valeur |
|------|-----|--------|
| Secret | `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID` | Identifiants de l'étape 1 |
| Variable | `AZURE_RESOURCE_GROUP` | `incidentradar-rg` |
| Secret | `POSTGRES_PASSWORD` | Mot de passe fort |
| Secret | `JWT_SECRET` | `openssl rand -base64 48` |
| Variable | `ADMIN_EMAIL` | Email du premier administrateur |
| Secret | `ADMIN_PASSWORD` | 12 caractères minimum |
| Secret | `CATALOGUE_INGESTION_KEY`, `COMMANDES_INGESTION_KEY` | Format `ir_<8 car.>_<secret>` (commande dans `.env.example`) |
| Secret (facultatif) | `ANTHROPIC_API_KEY` | Active l'assistant IA ; vide = assistant désactivé |
| Secret | `GHCR_READ_TOKEN` | Token GitHub (scope `read:packages`) pour que Azure lise les images |

## 3. Déployer

**Actions → Deploy to Azure → Run workflow.** Cocher *Public demo* pour une vitrine où les visiteurs
peuvent provoquer une panne (uniquement si l'instance ne surveille que la boutique de démo). Le workflow construit les cinq images, les publie
sur GitHub Container Registry, puis déploie le template. L'URL publique s'affiche à la fin du job.

Au premier démarrage, le worker peut redémarrer une ou deux fois le temps que l'API applique les
migrations : c'est attendu.

## Limites connues

- L'API passe de 1 à 3 instances selon la charge ; les limites de débit sont partagées dans PostgreSQL.
- Prometheus et Grafana ne sont pas déployés sur Azure ; les logs des conteneurs sont dans Log Analytics.
- La base n'est pas isolée dans un réseau privé (VNet) : acceptable pour une démonstration, pas pour une production.
