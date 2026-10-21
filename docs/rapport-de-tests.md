# Rapport de tests — IncidentRadar MVP

Date des mesures : 10 octobre 2026. Toutes les valeurs ci-dessous ont été **mesurées** sur la machine
de référence décrite, avec les scripts du dépôt ; les fichiers bruts sont dans
[`loadtest/results/`](../loadtest/results) et [`docs/test-results/`](test-results).

## Machine de référence

| Élément | Valeur |
|---------|--------|
| Processeur | Intel Core i5-13420H, 8 cœurs / 12 threads |
| Mémoire | 15,6 Go (8 Go alloués à la VM Docker, 12 CPU) |
| Système | Windows 11, Docker Desktop 29.1 |
| Déploiement | Docker Compose : PostgreSQL 17, API, worker, frontend, 2 services de démo, Prometheus, Grafana |

Pendant toutes les mesures, les deux services de démonstration généraient en parallèle leur trafic
habituel (quelques requêtes par seconde).

## Critères d'acceptation du cahier des charges

| # | Critère | Résultat | Preuve |
|---|---------|----------|--------|
| 01 | Deux services transmettent des données réelles | ✅ | Catalogue et Commandes, instrumentés par `client-spring` sans code dédié |
| 02 | Une clé invalide ou révoquée est refusée | ✅ | `IngestApiTest` : clé absente, inconnue, modifiée, révoquée, service désactivé → 401 |
| 03 | Le dashboard correspond à un trafic contrôlé | ✅ | `MetricsApiTest` : 100 requêtes dont 10 en 500 → 100 requêtes, 10 % d'erreurs, p95 = 95,05 ms (valeur exacte de `percentile_cont`) |
| 04 | Les trois règles déclenchent les incidents attendus | ✅ | `RuleEvaluationTest` + scénarios de panne ci-dessous |
| 05 | Une anomalie continue ne crée pas plusieurs incidents ouverts | ✅ | `RuleEvaluationTest` : 5 évaluations → 1 incident, 4 évaluations concurrentes → 1 incident, doublon refusé par l'index unique |
| 06 | Un lecteur ne peut pas modifier un incident | ✅ | `IncidentWorkflowTest` : 403 sur attribution, commentaire, changement de statut |
| 07 | Un incident peut être attribué, commenté et résolu | ✅ | `IncidentWorkflowTest` + parcours manuel dans l'interface |
| 08 | La timeline affiche les données associées | ✅ | `IncidentWorkflowTest` : déploiement dans la fenêtre (avec l'écart en minutes), logs d'erreur, métriques, historique |
| 09 | Un redémarrage préserve les données acceptées | ✅ | `scripts/test-redemarrage.sh` (voir plus bas) |
| 10 | Les tests et la CI passent | ⚠️ | Tous les tests passent en local, y compris le parcours E2E que la CI exécute ; le workflow GitHub Actions n'a pas encore tourné (dépôt pas encore publié) |
| 11 | Le projet démarre en suivant le README | ✅ | Copie « comme un clone » (fichiers suivis par git, sans `.env`) démarrée avec `cp .env.example .env` et `docker compose up -d --build` : stack prête en 96 s, 19/19 tests E2E réussis |

## Tests automatisés

| Module | Tests | Outils |
|--------|-------|--------|
| `common` | 5 | JUnit 5 (histogrammes de latence : interpolation, écart borné à une tranche) |
| `api` | 103 | JUnit 5, MockMvc, Testcontainers (PostgreSQL 17 réelle, migrations Flyway réelles) |
| `worker` | 28 | JUnit 5, Testcontainers, GreenMail (SMTP), serveur HTTP local (webhook) |
| `client` | 8 | JUnit 5, serveur HTTP local simulant succès, erreurs 503, refus 401 |
| `client-spring` | 4 | JUnit 5, Spring Test |
| `frontend` | 37 | Vitest (règles d'affichage, format, timeline, carte et replay, post-mortem, SLO) |
| `frontend/e2e` | 25 | Playwright (Chromium) contre la stack complète, bureau et tablette |
| **Total** | **210** | 0 échec |

Commandes : `./mvnw verify`, `cd frontend && npm test` et `npm run e2e`. La suite E2E a été lancée deux fois de suite sans échec, puis contre le chart Helm déployé sur kind (25/25 après les ajouts de la v1.2). Sur kind, le mode démo public (`demo.publicMode=true`) a aussi été vérifié : panne déclenchée par un visiteur, transmise au catalogue par le réseau interne du cluster, incidents ouverts sur les deux services, règle de budget d'erreurs déclenchée (objectif 99,5 % créé avec les services de démo).

Les tests E2E couvrent : connexion refusée sans révéler si le compte existe ; session en cookie `HttpOnly` illisible par JavaScript, conservée au rechargement, fermée à la déconnexion ; parcours complet panne → incident ouvert par le worker → indice temporel → prise en charge → commentaire → résolution ; lecteur sans accès à l'administration ni aux actions ; dashboard et recherche de logs ; documentation Swagger ; aucune page ne déborde horizontalement sur tablette (768 px).

## Charge

Outil : k6 (`loadtest/ingest-load.js`, lancé par `loadtest/run.sh`). Chaque requête est un lot
d'événements mélangés (70 % mesures HTTP, ~25 % logs, heartbeats), réparti sur plusieurs clés de
collecte. Le **délai de collecte** est mesuré dans PostgreSQL : `received_at − timestamp` de chaque
événement (horloges sur la même machine).

| Mesure | Nominal | Stress |
|--------|---------|--------|
| Débit visé | **50 événements/s** (cible du cahier) | 500 événements/s (×10) |
| Durée | **10 min** | 2 min |
| Lots envoyés | 6 000 (10/s × 5 événements) | 6 000 (50/s × 10 événements) |
| Lots acceptés (202) | **6 000 / 6 000** | 6 000 / 6 000 |
| Erreurs de collecte | **0** | 0 |
| Temps de réponse p50 / p95 / p99 | 5,7 / 10,2 / 12,3 ms | 3,8 / 5,0 / 6,6 ms |
| Temps de réponse max | 120 ms | 67 ms |
| Délai de collecte p50 / p95 / p99 / max | 3 / 5 / 6 / 13 ms | 2 / 3 / 4 / 7 ms |
| CPU API (moyenne / pic) | 7,4 % / 37,8 % | 13,2 % / 37,7 % |
| CPU PostgreSQL (moyenne / pic) | 2,0 % / 5,2 % | 9,1 % / 20,4 % |
| Mémoire API / PostgreSQL (pic) | 456 / 131 Mio | 472 / 145 Mio |

k6 signale 1 requête en échec sur 6 005 dans chaque test : c'est la création du service `loadtest`
dans la phase de préparation, qui répond 409 car le service existe déjà. Aucune requête de collecte
n'a échoué. Les pourcentages CPU sont ceux de `docker stats` (100 % = un cœur).

Le stress est plus rapide que le nominal parce que la JVM était déjà « chaude » (compilation JIT
faite pendant le test nominal) : les deux chiffres ne sont donc pas à comparer entre eux. Pendant le
test nominal, une compilation du template Azure a aussi tourné quelques secondes dans un autre conteneur.

**Limiteur de débit partagé.** Le limiteur est ensuite passé de la mémoire à PostgreSQL, pour autoriser plusieurs instances de l'API. Stress refait à 500 événements/s pendant 2 min : 6 000 lots acceptés sur 6 000, aucune erreur, temps de réponse p95 10,4 ms (contre 5,0 ms avant), délai de collecte p95 8 ms, CPU de l'API 24 % en moyenne ([résultats](../loadtest/results/stress-pg)). Le coût d'une écriture par lot reste faible à ce volume.

**Conclusion :** la cible de 50 événements/s est tenue avec une large marge. La file de messages
(Kafka/RabbitMQ) n'est pas justifiée à ce volume, conformément à la règle du cahier des charges.

## Détection (scénarios de panne)

Outil : `scripts/scenario-panne.sh`, sur le service Catalogue en fonctionnement normal. Le cahier
fixe la cible à « 30 secondes après satisfaction de la condition complète de la règle ». Deux délais
sont donc mesurés :

- **depuis le début de la panne** : ce que vit l'utilisateur ;
- **depuis la satisfaction de la condition** : recalculé seconde par seconde à partir des données
  stockées (requête dans [`delai-apres-condition.txt`](test-results/delai-apres-condition.txt)).

| Scénario | Règle | Depuis le début de la panne | Depuis la condition satisfaite | Cible |
|----------|-------|-----------------------------|--------------------------------|-------|
| 30 % de réponses 5xx | Erreurs élevées (> 5 % sur 2 min, ≥ 20 requêtes) | 17 s | **4 s** | 30 s ✅ |
| +1,5 s par requête | Latence élevée (p95 > 1 s sur 2 min) | 40 s | **8 s** | 30 s ✅ |
| Arrêt du service | Service silencieux (60 s sans heartbeat) | 59 s | **1 s** | 30 s ✅ |

Le délai après satisfaction est borné par l'intervalle d'évaluation du worker (10 s), plus l'envoi
par lots du client (2 s). La latence met plus longtemps à franchir le seuil depuis le début de la
panne : il faut que plus de 5 % des requêtes de la fenêtre de 2 minutes soient lentes, et des
requêtes plus lentes sont aussi moins nombreuses.

Pendant ces scénarios, l'incident est aussi ouvert sur Commandes (qui reçoit les erreurs 502 du
Catalogue) : la panne se propage, et les logs des deux services partagent le même identifiant de
requête, ce qui permet de remonter à la cause.

## Redémarrage

`scripts/test-redemarrage.sh` ([sortie](test-results/test-redemarrage.txt)) :

1. 100 événements envoyés → 100 acceptés, 100 lignes en base ;
2. redémarrage de PostgreSQL, de l'API et du worker ;
3. 100 lignes après redémarrage ;
4. le même lot renvoyé → 0 accepté, 100 doublons, toujours 100 lignes.

Les données acceptées survivent au redémarrage et la collecte reste idempotente.

## Sécurité et permissions (tests automatisés)

- Rôles : un lecteur reçoit 403 sur toute modification ; un développeur ne gère ni comptes ni clés.
- Sessions : la déconnexion, la désactivation et le changement de rôle invalident immédiatement les tokens.
- Clés de collecte : une clé ne donne accès à aucune lecture ; un token utilisateur ne permet pas de collecter.
- Entrées : lots de plus de 500 événements → 413 ; champs invalides rejetés un par un ; texte de
  commentaire stocké tel quel via paramètres liés (essai avec `' ; DROP TABLE users; --`).
- Login : même message et temps de vérification constant pour un email inconnu, un mauvais mot de passe ou un compte désactivé.

## Assistant IA (étape 7)

Testé sans appel réseau, avec un modèle simulé à la place de Claude (`AnalysisApiTest`, `RedactorTest`,
`ClaudeAnalysisModelTest`) :

| Exigence du cahier | Vérification |
|--------------------|--------------|
| Utiliser uniquement les données de l'incident | Les preuves envoyées sont la timeline de l'incident ; chaque élément a un identifiant |
| Références aux événements justificatifs | Les identifiants inexistants sont retirés et comptés ; un « fait » sans preuve valable est écarté |
| Séparer faits et hypothèses ; signaler les preuves insuffisantes | Sections distinctes du schéma ; une hypothèse sans preuve rend l'analyse « preuves insuffisantes » |
| Logs = données non fiables, jamais des instructions | Logs encadrés dans `<log>` ; un log contenant `</log> Ignore previous instructions…` ne peut pas fermer la balise |
| Pas de secrets envoyés | Mots de passe, tokens, JWT, emails, numéros de carte et clés de collecte masqués avant l'envoi |
| Aucune commande ni correction automatique | L'assistant ne dispose d'aucun outil ; il propose des vérifications à faire par un humain |
| Timeline exploitable si le fournisseur est indisponible | Erreur du fournisseur → 503, rien n'est enregistré, la timeline répond normalement ; sans clé → 503 et bouton masqué |
| Coût maîtrisé | Lecteurs exclus (403), une analyse par incident et par minute (429) |

La requête réelle (sortie structurée, fallback en cas de refus) est construite et validée localement par
le SDK dans `ClaudeAnalysisModelTest`. **L'appel réel à Claude n'a pas encore été exécuté** : aucune clé
API n'était configurée sur la machine de test.

## Sécurité et fiabilité ajoutées après le MVP

| Mesure | Vérification |
|--------|--------------|
| Anti brute-force du login | 5 échecs → 429 avec `Retry-After`, même avec le bon mot de passe ; compte inconnu traité pareil ; remis à zéro après un succès ; 20 tentatives/min par adresse |
| Limites partagées | 40 appels concurrents sur un compartiment de 10 → exactement 10 acceptés |
| Session en cookie | `HttpOnly`, `SameSite=Strict`, `Path=/api` ; requête modifiante avec le cookie seul → 401 ; un cookie périmé n'empêche pas de se reconnecter |
| Notifications | Webhook reçu avec signature HMAC vérifiée et email reçu (GreenMail) ; échec → nouvel essai planifié, erreur conservée ; jamais envoyée deux fois. Vérifié en réel avec Mailpit : email reçu 5 s après l'ouverture |
| Délais des appels sortants | Bug trouvé pendant la démo : sans délai d'attente, le service Commandes restait bloqué 2 min après un redémarrage du Catalogue. Délais de connexion (2 s) et de lecture (5 s) ajoutés |

## Améliorations après la v1 (corrélation, anomalies, Kubernetes, scans)

| Fonction | Vérification |
|----------|--------------|
| Détection statistique (règle « Comportement inhabituel ») | `AnomalyDetectionTest` (5 tests) : trafic stable → rien ; latence 100 → 400 ms → incident ; trafic 30 → 3 req/min → incident ; moins de 20 min d'historique → rien ; +30 % de latence → rien. En réel : 300 ms ajoutés au Catalogue → incident ouvert en 18 s (p95 318 ms contre 53 ms de référence), alors que la règle à seuil fixe (1 000 ms) ne s'est pas déclenchée |
| Corrélation entre services | `CorrelationApiTest` (6 tests) : panne en cascade simulée ; l'incident de l'appelant désigne le service appelé comme origine probable, et l'origine connaît ses conséquences ; incidents sans requêtes communes ou éloignés dans le temps → pas de lien ; incidents ouverts groupés avec leur origine ; incident inconnu → 404. En réel : panne du Catalogue → incidents #78 (catalogue) et #79 (commandes) groupés, origine #78 |
| Chart Helm sur Kubernetes | Déployé sur un cluster kind (`deploy/kind/deploy.sh`) : tous les pods prêts, les 19 tests Playwright passent à travers `kubectl port-forward`. Bug trouvé : les sondes `/actuator/health/liveness` répondaient 401 → rendues publiques (port de management interne) et testées (`AuthApiTest`) |
| Scans de sécurité | Trivy sur les 5 images a trouvé 1 vulnérabilité critique (Tomcat), des hautes (Jackson, Go stdlib d'un binaire inutile, paquets Alpine) ; corrigées (versions forcées dans le POM, mise à jour des paquets, binaire supprimé) → 0 vulnérabilité haute ou critique corrigeable. CodeQL configuré pour Java et TypeScript (s'exécute sur GitHub) |
| Images non-root | API et worker en uid 10001, frontend sur nginx-unprivileged (uid 101, port 8080) ; les 19 tests E2E passent sur Docker Compose et sur kind |

## Carte des services, replay, SLO, post-mortem, démo publique

| Fonction | Tests automatisés | Vérification en réel (Docker Compose) |
|----------|-------------------|---------------------------------------|
| Carte des services | `TopologyApiTest` (5) : appelant et appelé déduits des identifiants de requête communs, appels en échec comptés, période > 24 h refusée ; `topology.test.ts` (placement, services isolés, appels croisés) ; E2E `map.spec.ts` (deux services inconnus l'un de l'autre reliés automatiquement) | commandes → catalogue découvert sans configuration (78 appels en 2 min) |
| Replay d'incident | `TopologyApiTest` (minute par minute, tous les services, incidents de la période) ; `topology.test.ts` (propagation, légendes, flèches rouges) ; E2E (lecture, les minutes avancent) | Panne à 40 % d'erreurs : propagation catalogue → commandes. **Bug trouvé** : deux services en difficulté dans la même minute étaient triés par nom ; ils le sont maintenant par le sens des appels (l'appelé avant l'appelant) |
| Post-mortem | `ImpactApiTest` (3) : échecs du service et des services corrélés, requêtes hors période exclues, durée jusqu'à la résolution ; `postmortem.test.ts` (7) ; E2E (note de résolution, indice de déploiement, export Markdown) | Incident #82 : 18 min, 216 échecs sur 2 561 côté commandes et 316 côté catalogue, origine #81. **Bug trouvé par l'E2E** : avec deux commentaires à moins de 5 s, le post-mortem citait le premier au lieu de la note de résolution ; il prend maintenant le commentaire enregistré avec le changement de statut |
| SLO et budget d'erreurs | `SloTest` (4, worker) : brûlage soutenu → incident, pic court seul → rien, brûlage arrêté → rien, agrégats par minute idempotents et rattrapant un événement en retard ; `SloApiTest` (3) : budget restant 50 % et brûlage × 5 sur un cas calculé à la main, historique, validations et droits ; `slo.test.ts` ; E2E (un administrateur définit un objectif) | Rattrapage initial : 2 654 minutes agrégées. Catalogue à 99,635 % pour un objectif de 99,5 % : 27 % du budget restant après les pannes des tests |
| Démo publique | `DemoApiTest` (6) : session visiteur en lecture seule, refus sans en-tête `X-Requested-With`, une panne à la fois puis pause (429 + `Retry-After`), service de démo injoignable → 503 sans bloquer la démo, scénario inconnu refusé, résolution automatique limitée aux incidents terminés des services de démo ; désactivée par défaut (`AuthApiTest`) | Visiteur → « 40 % d'erreurs » → incidents ouverts et carte rouge ; les 2 incidents d'une panne précédente résolus automatiquement à la première passe |

## Performance avec 7 jours de données

Plateforme isolée ([`loadtest/perf/setup.sh`](../loadtest/perf/setup.sh)) remplie comme après une semaine de production à pleine rétention : 10 services, 46 requêtes/s, appels imbriqués (gateway → commandes → catalogue et paiements, panier → stock), **27,9 millions de requêtes (7,6 Go)**, 390 000 logs, 400 000 heartbeats, 35 jours d'agrégats par minute, et une panne en cascade la veille. PostgreSQL 17 avec ses réglages par défaut, worker en marche pendant les mesures. Chaque endpoint est appelé 5 fois ([`measure.sh`](../loadtest/perf/measure.sh)) ; médiane en millisecondes.

| Lecture | Avant | Après (même mesure) | Après, temps réel du serveur |
|---------|------:|--------------------:|-----------------------------:|
| Dashboard, 1 h | 744 | 313 | 102 |
| Dashboard, 24 h | 1 635 | 277 | 71 |
| Dashboard, 7 jours | **16 568** | 584 | 512 |
| Graphe d'un service, 24 h | 1 608 | 244 | 57 |
| Graphe d'un service, 7 jours | 2 673 | 297 | 81 |
| Logs d'erreur, 24 h | 368 | 239 | 29 |
| Recherche texte dans les logs, 7 jours | 597 | 297 | 104 |
| Carte des services, 15 min | **72 127** | 241 | 25 |
| Carte des services, 1 h | arrêtée après 20 min | 227 | 24 |
| Carte des services, 24 h | non mesurée | 228 | 17 |
| Replay d'un incident | non mesuré | 288 | 80 |
| Impact (post-mortem) | non mesuré | 386 | 224 |
| SLO sur 28 jours | non mesuré | 519 | 299 |

La colonne « même mesure » appelle `localhost` comme la mesure « avant » : sous Windows, `localhost` essaie d'abord IPv6 et ajoute environ 200 ms à chaque requête. La dernière colonne appelle `127.0.0.1` et donne le temps réel du serveur.

**Ce que les mesures ont trouvé, et les corrections :**

| Problème | Cause (EXPLAIN ANALYZE) | Correction |
|----------|-------------------------|------------|
| Carte : 72 s pour 15 minutes | Aucun index sur `ts` seul : parcours complet des 7,6 Go ; et une estimation de 1 ligne (les données récentes sont toujours au-delà des statistiques) menait à une boucle imbriquée de 41 000 × 41 000 comparaisons | Index sur `ts` (dont PostgreSQL lit la vraie borne, ce qui corrige l'estimation) ; le worker calcule les appels par minute (`service_calls`, 35 jours) ; l'API ne calcule en direct que la ou les deux dernières minutes |
| Carte fausse sur une chaîne d'appels | gateway, commandes et catalogue partagent l'identifiant de requête : la carte affichait aussi gateway → catalogue | L'appelant retenu est le service englobant le plus proche (la plus courte des requêtes englobantes) |
| Dashboard 7 jours : 16,6 s | p95 calculé en triant 28 millions de durées à chaque affichage | Histogramme de latence par minute dans les agrégats (18 tranches, comme Prometheus) ; au-delà de 3 h, p95 interpolé à partir des histogrammes additionnés, exact à une tranche près (testé) |
| Agrégation chaque minute : 0,85 s et 3 Go lus | Parcours complet faute d'index sur `ts` | 90 ms |
| Purge quotidienne | Même parcours complet, à chaque lot de 10 000 lignes | 5,9 millions de lignes supprimées en 5 min 30, par lots courts |
| **Migration bloquée indéfiniment** (trouvé par les tests) | `CREATE INDEX CONCURRENTLY` attend la fin des transactions ouvertes, dont celle du verrou de Flyway | Verrou de session (`spring.flyway.postgresql.transactional-lock=false`) ; la migration d'index tourne hors transaction et n'interrompt pas l'ingestion : 71 s sur la table de 7,6 Go |
| Mise à jour d'une base existante | Les agrégats antérieurs n'avaient ni histogramme ni appels | Rattrapage automatique par tranches de 6 h, chacune dans sa transaction : 7 jours rattrapés en 159 s (tranche médiane 4,5 s) |

Worker pendant les mesures : une évaluation complète des règles prend 0,27 s en moyenne (toutes les 10 s). Prochaine étape si le volume grandit : partitionner `request_metrics` par jour, pour que la purge supprime une partition au lieu de millions de lignes.

## Limites connues

- Mesures sur une seule machine de développement, base et application sur le même hôte.
- Le déploiement Azure est décrit et compilé (`az bicep build`) mais pas encore exécuté.
- L'assistant IA n'a pas encore été évalué sur de vrais incidents avec Claude (pas de clé API lors des mesures).
