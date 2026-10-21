# Préparer un entretien sur IncidentRadar

Questions qu'un recruteur ou un ingénieur peut poser sur le projet, avec une réponse courte et l'endroit du code qui la prouve. Répondez avec vos mots ; l'important est de savoir **pourquoi** chaque choix a été fait et **ce qu'il coûte**.

## Le projet en 30 secondes

> « IncidentRadar est une plateforme de supervision : des applications Spring Boot envoient logs et métriques, un worker détecte les anomalies et ouvre des incidents sans doublon, et l'interface aide à investiguer : carte des services découverte automatiquement, replay de la panne, origine probable, post-mortem, budget d'erreurs. Java 21 / Spring Boot 4, PostgreSQL, React, déployé avec Docker, Kubernetes ou Azure, environ 200 tests automatisés. »

## Architecture

**Pourquoi un monolithe modulaire et un worker séparé, pas des microservices ?**
Une équipe, 50 événements/s : des microservices ajouteraient réseau, déploiements et cohérence distribuée sans bénéfice. Le worker est séparé parce que son rythme (toutes les 10 s) et sa charge sont différents de l'API, et pour que l'API puisse passer à plusieurs instances. Modules Maven : `common`, `api`, `worker`.

**Pourquoi PostgreSQL pour des métriques, et pas une base de séries temporelles ?**
Les volumes mesurés le permettent (test de charge k6 : 50 évts/s pendant 10 min). `percentile_cont`, les index partiels et les upserts font le travail. Pour les longues périodes, des agrégats par minute (`request_minutes`, 35 jours) évitent de garder les données brutes. Une base dédiée serait une brique de plus à opérer ; elle se justifierait avec des mesures montrant une saturation.

**Pourquoi pas de Kafka ?**
Même règle : pas de composant sans mesure qui le justifie. L'ingestion est idempotente (`ON CONFLICT DO NOTHING` sur `(service_id, event_id)`) et le client renvoie les lots en cas d'échec : un lot renvoyé n'est stocké qu'une fois.

## Fiabilité

**Comment garantissez-vous un seul incident ouvert par service et par règle, même avec deux workers ?**
Par la base, pas par le code : index unique partiel `(service_id, rule_id) WHERE status <> 'RESOLVED'` (`V3__alert_rules_and_incidents.sql`). En plus, un verrou consultatif PostgreSQL (`pg_try_advisory_xact_lock`) laisse un seul worker évaluer à la fois (`RuleEvaluationJob`).

**Une notification peut-elle être perdue si le worker plante ?**
Non : outbox transactionnelle. La ligne de notification est écrite dans la même transaction que le changement d'incident ; le worker la livre ensuite avec reprises et backoff, en réservant les lignes par `FOR UPDATE SKIP LOCKED`. Coût : livraison « au moins une fois », un destinataire peut recevoir un doublon ; il peut le reconnaître à l'identifiant de l'incident et au type d'événement (`incident.opened`, `incident.resolved`…). Ajouter un identifiant de livraison serait l'étape suivante.

**Comment le rate limiting fonctionne-t-il avec plusieurs instances de l'API ?**
Seaux à jetons dans PostgreSQL, rechargés et consommés en un seul upsert atomique (`RateLimiter`). Un limiteur en mémoire donnerait des compteurs différents par instance. Test : 40 appels concurrents sur un seau de 10 → exactement 10 acceptés.

**Que se passe-t-il si un client envoie des événements en retard ?**
Ils sont acceptés jusqu'à 7 jours. Le job d'agrégation recalcule les 10 dernières minutes à chaque passage (upsert idempotent) et rattrape tout seul après un arrêt (`RollupJob`).

## Détection

**Pourquoi une règle statistique en plus des seuils fixes ?**
Un seuil fixe (1 s) ne voit pas une latence passée de 50 à 300 ms, normale pour un service, anormale pour un autre. La règle compare chaque service à sa propre heure précédente (z-score), avec un écart-type plancher pour ne pas alerter sur le bruit, et reste silencieuse sans 20 minutes d'historique.

**Pourquoi pas du machine learning ?**
Un modèle est opaque, à entraîner et à surveiller. Un écart statistique s'explique dans l'incident (« p95 de 318 ms contre 53 ms habituellement, 8 écarts-types ») et suffit au besoin.

**Qu'est-ce qu'un burn rate, et pourquoi deux fenêtres ?**
Le budget d'erreurs, c'est ce que l'objectif autorise d'échecs (0,5 % pour 99,5 %). Le burn rate, c'est le taux d'erreurs divisé par ce budget : à 1, le budget dure toute la fenêtre ; à 14,4, 2 % d'un budget de 30 jours partent en une heure. On exige 1 h **et** 5 min au-dessus du seuil : la fenêtre longue ignore un pic isolé, la courte arrête l'alerte vite une fois le problème corrigé (méthode du Google SRE workbook, testée dans `SloTest`).

## Investigation

**Comment la carte des services est-elle construite sans configuration ?**
client-spring réutilise l'en-tête `X-Request-Id` reçu et l'envoie avec chaque requête mesurée. Si deux services ont mesuré le même identifiant, l'un a appelé l'autre : l'appelant est celui dont la requête commence avant et dure plus longtemps, car elle englobe l'appel (`TopologyService`). Limite : un service qui ne propage pas l'en-tête n'apparaît pas relié.

**Comment déterminez-vous l'origine probable d'une panne ?**
Deux incidents proches dans le temps sont liés s'ils ont au moins 3 requêtes en échec communes dans leurs logs d'erreur. Le service qui a journalisé l'erreur en premier est l'origine probable : le service appelé échoue, puis son appelant rapporte l'échec (`CorrelationService`). C'est affiché comme une piste, jamais comme une cause prouvée.

**Comment l'assistant IA évite-t-il d'inventer ?**
Il ne reçoit que les preuves de l'incident, chacune avec un identifiant (`L12`, `D3`…) ; il doit les citer, et chaque citation est vérifiée : un identifiant inexistant est retiré, un « fait » sans preuve est écarté. Faits et hypothèses sont deux sections distinctes d'une sortie structurée (schéma JSON). Les logs sont traités comme des données non fiables, encadrés pour qu'un log ne puisse pas injecter d'instructions, et les secrets sont masqués avant l'envoi.

## Sécurité

**Comment sont stockées les sessions ?**
JWT court signé, dans un cookie `HttpOnly`, `SameSite=Strict` : un script injecté ne peut pas le lire. Chaque utilisateur a un `token_version` en base : déconnexion, désactivation ou changement de rôle invalident immédiatement tous ses tokens. Les requêtes modifiantes exigent un en-tête `X-Requested-With`, qu'un autre site ne peut pas envoyer (CSRF).

**Comment sont protégées les clés de collecte ?**
Seul un hash SHA-256 est stocké, comparé en temps constant ; un préfixe public sert à la recherche. Une clé ne donne accès à aucune lecture, et un token utilisateur ne permet pas de collecter.

**Le mode démo public n'est-il pas dangereux ?**
Il est désactivé par défaut. Le visiteur est lecteur, une seule panne à la fois pour tout le monde (ligne verrouillée en base, donc même avec plusieurs instances), pause entre deux, et la panne s'arrête d'elle-même côté service de démo. L'API appelle une adresse configurée, jamais une valeur de la requête. La session visiteur exige l'en-tête anti-CSRF.

**Qu'avez-vous trouvé avec Trivy ?**
Une vulnérabilité critique dans Tomcat, des hautes dans Jackson, la bibliothèque standard Go d'un binaire inutile et des paquets Alpine. Corrigées par des versions forcées dans le POM, la mise à jour des paquets à la construction et la suppression du binaire. La CI échoue désormais sur toute vulnérabilité haute ou critique corrigeable.

**Comment savez-vous que ça tient avec beaucoup de données ?**
Je l'ai mesuré : une base remplie comme après une semaine (28 millions de requêtes, 7,6 Go), chaque endpoint chronométré (`loadtest/perf`). La carte des services prenait 72 s : `EXPLAIN ANALYZE` montrait un parcours complet de la table (pas d'index sur `ts` seul) et une estimation fausse — les données récentes sont toujours au-delà des statistiques, PostgreSQL croyait à 1 ligne et faisait une boucle imbriquée. Corrections : index sur `ts` (le planificateur lit alors la vraie borne), appels pré-calculés par minute par le worker, histogrammes de latence pour les longues périodes. Tout passe sous 0,6 s ; tableau avant/après dans le rapport de tests.

**Pourquoi des histogrammes, et pas le p95 de chaque minute ?**
Des p95 ne s'additionnent pas : la moyenne ou le maximum des p95 de 10 000 minutes n'est pas le p95 de la semaine. Un histogramme, si : on additionne les compteurs de chaque tranche, puis on interpole dans la tranche qui contient le 95e centile. L'erreur est bornée par la largeur de la tranche ; c'est ce que fait Prometheus.

**Un piège de migration ?**
`CREATE INDEX CONCURRENTLY` ne bloque pas les écritures, mais attend la fin des transactions ouvertes, et Flyway garde son verrou dans une transaction : la migration attendait indéfiniment. Les tests l'ont montré ; correction par un verrou de session. Sur 7,6 Go, l'index se construit en 71 s pendant que l'ingestion continue.

## Tests et qualité

**Pourquoi Testcontainers plutôt que H2 ?**
H2 ne se comporte pas comme PostgreSQL pour `percentile_cont`, les index partiels ou `FOR UPDATE SKIP LOCKED`, au cœur du projet. Les tests tournent sur un vrai PostgreSQL 17 avec les vraies migrations Flyway.

**Un bug que les tests ont trouvé ?**
- Sans délai d'attente sur les appels HTTP, Commandes restait bloqué 2 minutes après un redémarrage du Catalogue : délais de connexion et de lecture ajoutés.
- Les sondes Kubernetes renvoyaient 401 : trouvé en déployant sur kind.
- Le test E2E du post-mortem a montré qu'avec deux commentaires rapprochés, le mauvais était cité comme note de résolution.

**Comment le projet est-il déployé ?**
Docker Compose en local ; chart Helm testé à chaque push sur un cluster kind avec la suite Playwright ; Azure Container Apps et PostgreSQL Flexible Server décrits en Bicep. Images non-root ; sur Kubernetes, les conteneurs applicatifs ont un système de fichiers en lecture seule et aucune capability.

## Questions pièges

**Qu'est-ce que vous feriez autrement ?**
Exemples honnêtes : OpenTelemetry pour ne pas dépendre d'un client maison ; une file de messages si le volume d'ingestion dépassait ce que PostgreSQL absorbe ; un vrai traçage pour la carte des services quand des services ne propagent pas l'identifiant.

**Quelle est la limite principale ?**
Les mesures de charge viennent d'une seule machine, et l'assistant IA n'a pas encore été évalué sur de vrais incidents avec une clé API. C'est écrit dans le rapport de tests (« Limites connues ») : ne pas le cacher.

**Avez-vous tout écrit seul ?**
Répondez honnêtement sur la façon dont vous avez travaillé (outils, assistants IA, revue de code) ; ce qui compte en entretien, c'est de pouvoir expliquer et défendre chaque choix ci-dessus.
