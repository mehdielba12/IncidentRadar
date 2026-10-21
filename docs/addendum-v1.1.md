# Addendum v1.1 au cahier des charges

Ce document complète le [cahier des charges v1.0](cahier-des-charges-v1.0.pdf). Le périmètre MVP ne change pas ; la stack backend est modifiée pour correspondre au marché visé.

## Stack retenue

Remplace le tableau « Architecture du MVP » du cahier v1.0 (qui proposait FastAPI + worker Python).

| Composant | Choix | Raison |
|-----------|-------|--------|
| Backend | Java 21 + Spring Boot 4.1 (Web, Security, Data JPA, Validation) | Stack la plus demandée pour le backend sur le marché marocain (ESN, banques). |
| Organisation du code | Maven multi-module : `common`, `api`, `worker` | Le worker reste un processus séparé de l'API, comme prévu au cahier. |
| Base de données | PostgreSQL 17, migrations Flyway | |
| Authentification | Spring Security, JWT signé de courte durée, `token_version` par utilisateur | La déconnexion et la désactivation d'un compte invalident immédiatement les tokens émis. |
| Frontend | React + TypeScript (Vite), Recharts | |
| Tests | JUnit 5, Testcontainers (vraie PostgreSQL), MockMvc ; Vitest et Playwright côté frontend | Les requêtes d'agrégation (p95) utilisent des fonctions propres à PostgreSQL. |
| Observabilité de la plateforme | Spring Actuator + Micrometer, export Prometheus | |
| Services de démonstration | Deux applications Spring Boot (Catalogue, Commandes) et un client Java de collecte | |
| Assistant AI (extension) | SDK officiel Anthropic pour Java, Claude Opus 5.5, sorties structurées | Accès direct aux sorties structurées (schéma JSON) et aux fallbacks en cas de refus, plutôt qu'une couche d'abstraction multi-fournisseurs. |
| Environnement et CI | Docker Compose, GitHub Actions | |
| Déploiement | Azure | |
| File de messages | Aucune dans le MVP | Ajoutée seulement si les tests de charge la justifient (règle du cahier v1.0). |

## Ajouts au périmètre

| # | Ajout | Étape | Motivation |
|---|-------|-------|------------|
| A1 | Déploiement de la démonstration sur Azure avec HTTPS. | 6. Validation | Démonstration accessible en ligne. |
| A2 | Endpoint Prometheus pour l'API et le worker, avec un dashboard Grafana d'exemple. | 6. Validation | Interopérabilité avec les outils d'observabilité standards. Ne remplace pas le dashboard IncidentRadar. |
| A3 | L'assistant AI reste l'extension prioritaire. | 7. Extension | Intégration LLM contrôlée : preuves citées, faits séparés des hypothèses. |
