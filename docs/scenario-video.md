# Scénario de la vidéo de démonstration (3 min)

Livrable du cahier des charges : « vidéo de 2 à 3 minutes : panne, détection, investigation, résolution ».
Le script [`scripts/demo.sh`](../scripts/demo.sh) pilote la démo : chaque étape attend que vous
appuyiez sur Entrée, ce qui laisse le temps de filmer et de commenter.

## Préparation (hors caméra)

1. `docker compose up -d` puis `scripts/demo.sh` : il remet la démo dans un état propre (≈ 2 min).
2. Navigateur à 1 400 px de large, zoom 100 %, connecté en administrateur sur http://localhost:3000.
3. Enregistreur d'écran (OBS, ou `Win + Alt + R` sous Windows), micro testé.

## Déroulé

| Temps | À l'écran | Ce que vous dites (exemple) |
|-------|-----------|------------------------------|
| 0:00 – 0:15 | Dashboard, deux services verts | « IncidentRadar surveille une boutique de démonstration : un service Catalogue et un service Commandes, intégrés par une dépendance Spring Boot, sans code. » |
| 0:15 – 0:25 | Étape 1 : déploiement 1.4.0 | « On déploie une nouvelle version du catalogue ; le déploiement est enregistré. » |
| 0:25 – 0:50 | Étape 2 : panne injectée, notification « Nouvel incident » | « Cette version a un bug : 30 % des requêtes échouent. En moins de 30 secondes, un incident s'ouvre sur le catalogue, puis sur Commandes, qui l'appelle. Un seul par service, même si la panne continue. » |
| 0:50 – 1:10 | Étape 3 : Carte des services, puis liste des incidents | « Personne n'a déclaré que Commandes appelle le Catalogue : IncidentRadar le déduit des identifiants de requête. La flèche est rouge : la panne passe par cet appel. Les deux incidents sont groupés, le catalogue est désigné comme origine probable. » |
| 1:10 – 1:45 | Page de l'incident : replay ▶ ×4, indice temporel, logs | « Le replay rejoue la panne minute par minute : le catalogue tombe, puis Commandes. L'indice temporel signale le déploiement 1.4.0 juste avant : une piste, pas une preuve. » (Avec une clé Anthropic : « Analyser l'incident », faits et hypothèses avec leurs preuves citées.) |
| 1:45 – 2:10 | Étapes 4 et 5 : rollback, prise en charge, commentaire, résolution | « Retour à la version précédente. Je prends l'incident, je note l'action et je le résous ; tout est historisé. » |
| 2:10 – 2:35 | Post-mortem, puis page SLO | « Le post-mortem est rédigé à partir des données : durée, requêtes perdues sur chaque service, chronologie, pistes avec leur source ; l'équipe complète la cause racine. Et la panne a consommé une part du budget d'erreurs : objectif 99,5 % sur 28 jours. » |
| 2:35 – 3:00 | README (captures, schéma) ou rapport de tests | « Le tout est testé de bout en bout : environ 210 tests, PostgreSQL réel, Playwright, déploiement Kubernetes en CI, analyse de sécurité. Et une démo publique permet à chacun de casser la boutique lui-même. » |

## Conseils

- Gardez la souris immobile pendant les phrases, et coupez les attentes au montage.
- Montrez un seul incident ; évitez les données de test (`e2e-…`) dans la liste en lançant le script de préparation.
- Exportez en 1080p ; ajoutez la vidéo au README (lien YouTube non répertorié ou fichier dans une release GitHub).
