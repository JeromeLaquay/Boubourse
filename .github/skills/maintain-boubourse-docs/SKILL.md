---
name: maintain-boubourse-docs
description: Maintient la documentation technique française de Boubourse à partir du code, des migrations et de la configuration vérifiés. À utiliser quand une modification du dépôt change l’architecture, les flux externes ou internes, la base de données, les routes, les pages, le démarrage, la configuration ou l’exploitation documentés.
---

# Maintenir la documentation Boubourse

La référence technique à maintenir est [`docs/architecture.md`](../../../docs/architecture.md). Le [README](../../../README.md) reste le point d’entrée et le guide de démarrage; conserve son lien vers la documentation. Ce skill et la documentation se référencent mutuellement.

## Procédure

1. Lire les consignes du dépôt applicables et le diff fonctionnel concerné. Repérer les définitions réelles avant de modifier la documentation.
2. Vérifier les sources selon le sujet:
   - routes et réponses: `backend/src/main/java/fr/boubourse/api/BoubourseController.java` et `ApiModels.java`;
   - orchestrations, planification et règles: `backend/src/main/java/fr/boubourse/service/`;
   - persistance: `backend/src/main/resources/db/migration/` et `backend/src/main/java/fr/boubourse/repository/`;
   - fournisseurs externes: `MarketDataClient.java`, `AiForecastClient.java` et `market-data/main.py`;
   - pages et appels API: `frontend/pages/`, `frontend/app.vue`, `frontend/nuxt.config.ts`;
   - déploiement et variables: `compose.yaml`, `.env.example`, `backend/src/main/resources/application.yml` et Dockerfiles.
3. Mettre à jour uniquement les sections directement concernées de `docs/architecture.md`. Actualiser aussi `README.md` seulement si le démarrage, la configuration, les commandes ou le rôle de point d’entrée ont changé.
4. Maintenir les diagrammes Mermaid en phase avec les relations et flux vérifiés. Montrer les entrées et sorties des systèmes externes et la coordination interne distinctement. Un stockage, un endpoint ou un échange absent du code ne doit pas être ajouté.
5. Pour un point qu’on ne peut pas confirmer, le qualifier comme inconnu, non versionné ou dépendant de l’environnement; ne pas en déduire une valeur ou un comportement.
6. Vérifier les chemins et liens Markdown touchés, la syntaxe des blocs Mermaid et les références aux commandes/tests. Exécuter les validations documentaires existantes; si une documentation liée à du code a changé, exécuter les tests ciblés correspondants.
7. Ne modifier aucun comportement applicatif dans le cadre d’une simple mise à jour documentaire. Si la documentation révèle un écart ou une ambiguïté dans le produit, le signaler séparément au lieu de le corriger implicitement.

## Invariants documentaires

- Rédiger en français, avec des descriptions concises et des chemins de dépôt relatifs.
- Décrire les routes depuis leurs annotations, les tables depuis les migrations et les flux depuis les clients réels.
- Séparer les anciens scores historiques des prévisions IA courantes; ne pas présenter la démo comme donnée réelle.
- Ne jamais écrire de secret, inventer un mapping Marketstack, affirmer une couverture fournisseur ou présenter un score comme une probabilité ou un conseil financier.
- Après chaque changement de documentation, contrôler les liens entre `README.md`, `docs/architecture.md` et ce `SKILL.md`.
