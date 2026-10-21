# Addendum v1.2 au cahier des charges

Ce document complète le [cahier des charges v1.0](cahier-des-charges-v1.0.pdf) et l'[addendum v1.1](addendum-v1.1.md). Les 7 étapes du plan de réalisation sont terminées et validées ([rapport de tests](rapport-de-tests.md)) ; les ajouts ci-dessous les prolongent sans en modifier les règles. Chaque ajout reste soumis aux principes du cahier : données de l'incident uniquement, distinction entre faits et pistes, pas d'action automatique sur les applications surveillées.

## Ajouts au périmètre

| # | Ajout | Motivation | Exigences |
|---|-------|------------|-----------|
| A4 | **Notifications** (webhook signé HMAC, email) à l'ouverture, au retour et à la résolution d'un incident | Une équipe n'a pas le tableau de bord ouvert en permanence. | Outbox transactionnelle : aucune notification perdue si le worker s'arrête, aucune détection ralentie par un destinataire lent ; livraison au moins une fois avec reprises. |
| A5 | **Corrélation entre services** : incidents liés par des requêtes en échec communes, avec une origine probable | Une panne d'un service fait échouer ses appelants : plusieurs incidents, une seule cause. | Lien seulement avec au moins 3 requêtes communes et des incidents proches (± 5 min) ; l'origine est présentée comme une piste. |
| A6 | **Détection statistique** : écart à la référence propre à chaque service (z-score sur l'heure précédente) | Les seuils fixes ignorent une latence passée de 50 à 300 ms, ou une chute de trafic. | Silencieuse sans 20 minutes d'historique ; écart-type plancher pour ne pas alerter sur le bruit. |
| A7 | **Carte des services** découverte à partir des identifiants de requête, et **replay** d'un incident minute par minute | Comprendre par où une panne se propage, sans maintenir de schéma des dépendances. | Aucune configuration ; une flèche n'est rouge que si ses deux extrémités sont en difficulté. |
| A8 | **Post-mortem** rédigé à partir des données de l'incident (impact, chronologie, pistes, résolution), export PDF et Markdown | Le retour d'expérience est souvent sauté faute de temps. | Brouillon : chaque piste porte sa source, la cause racine et les actions restent à l'équipe. |
| A9 | **Objectifs de disponibilité (SLO)** et budget d'erreurs, avec alerte sur le rythme de consommation (burn rate) | Mesurer la fiabilité par rapport à un engagement, pas seulement par seuils. | Fenêtre de 28 jours via des agrégats par minute conservés 35 jours ; alerte multi-fenêtres (1 h et 5 min). |
| A10 | **Mode démo public** : session visiteur en lecture seule et bouton qui provoque une panne de 2 minutes | Montrer le produit en fonctionnement à une personne qui n'a que quelques minutes. | Désactivé par défaut ; une panne à la fois, pause entre deux ; arrêt automatique de la panne ; résolution automatique des incidents de démo. |
| A11 | **Déploiement Kubernetes** (chart Helm) testé en CI sur un cluster kind, et **analyses de sécurité** (CodeQL, Trivy) | Montrer un déploiement reproductible et une chaîne de livraison surveillée. | Conteneurs non-root ; la CI échoue sur une vulnérabilité haute ou critique corrigeable. |
| A12 | **Performance à pleine rétention** mesurée (7 jours, 28 millions de requêtes) et optimisée : index temporels, appels et histogrammes de latence agrégés par minute | Une plateforme de supervision doit rester rapide quand ses données s'accumulent. | Toutes les lectures sous 0,6 s ; migrations sans interruption de l'ingestion. |

## Hors périmètre (inchangé)

- Aucune correction automatique : ni l'assistant IA ni le mode démo n'agissent sur une application autre que la boutique de démonstration.
- Pas de file de messages ni de base de séries temporelles : PostgreSQL suffit aux volumes mesurés (règle du cahier v1.0), y compris pour les agrégats sur 35 jours.
- Pas de traçage distribué complet : l'identifiant de requête propagé suffit pour la corrélation et la carte des services.
