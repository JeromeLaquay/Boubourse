# Boubourse

Application française de suivi et d’évaluation de prévisions quotidiennes sur un univers fixe de 12 actions et 8 ETF européens. Outil d’expérimentation uniquement : aucune recommandation d’achat/vente ni passage d’ordre.

## Documentation technique

La [documentation d’architecture](docs/architecture.md) décrit les composants, les flux, la base de données, l’API et l’interface à partir des définitions du dépôt. Pour la maintenir à jour après une évolution du code, utiliser le [skill Copilot de maintenance documentaire](.github/skills/maintain-boubourse-docs/SKILL.md).

## Démarrer l’API, le service de marché et PostgreSQL

Prérequis : Docker Desktop avec Compose.

1. Copier `.env.example` vers `.env`. Renseigner `MARKETSTACK_API_KEY`, `MARKETSTACK_MONTHLY_REQUEST_LIMIT` et `MARKETSTACK_SYMBOL_MAP` (voir ci-dessous). Pour l’import de départ, définir `MARKETSTACK_HISTORY_START=AAAA-MM-JJ` dans la limite de l’historique couvert par l’abonnement.
2. Pour activer les prévisions, renseigner `AI_FORECAST_BASE_URL` (par exemple `https://api.openai.com/v1` ou `http://host.docker.internal:11434/v1` pour Ollama en local), `AI_FORECAST_MODEL` (un modèle disponible sur ce service) et `AI_FORECAST_API_KEY` si le fournisseur l’exige. L’URL doit exposer un endpoint compatible `POST /chat/completions`.
3. À la racine, lancer `docker compose up --build` et consulter `docker compose logs -f backend` pour suivre l’import initial. Vérifier `http://localhost:8080/api/dashboard` et `http://localhost:8001/health`.

Compose démarre PostgreSQL, le backend Spring et le service Python. Flyway crée le schéma, puis le backend initialise l’univers de 20 actifs. Avec `MARKETSTACK_HISTORY_START`, le premier démarrage importe les cours de cette date jusqu’à la dernière séance terminée. La date de fin de cet import et la progression par symbole sont enregistrées dans PostgreSQL : un redémarrage avec la même date de départ reprend les tranches incomplètes, sans redemander les tranches importées. Sans date de départ, aucun import historique n’est déclenché au démarrage. L’import ne génère pas de prévisions rétrospectives.

Pour arrêter : `docker compose down`. `docker compose down -v` supprime les données PostgreSQL et le compteur local du quota Marketstack.

## Démarrer le frontend

Prérequis : Node.js 22.22+.

```sh
cd frontend
npm install
npm run dev
```

Le frontend utilise `http://localhost:8080/api` par défaut. Pour changer l’adresse, définir `NUXT_PUBLIC_API_BASE`.

Le tableau de bord affiche les données réelles par défaut. Le mode « démo fictive » reste disponible : ses exemples sont signalés, ne sont jamais persistés et n’appellent pas l’API.

## Données de marché et quotas

Les cours OHLCV passent par l’[API Marketstack v2](https://docs.apilayer.com/marketstack/docs/marketstack-api-v2-v-2-0-0) (`/v2/eod`). L’import utilise des tranches de 1 000 jours calendaires au maximum par symbole. Une réponse tronquée ou ambiguë n’est pas importée. Les clés restent dans l’environnement serveur. La limite mensuelle configurée vaut `0` par défaut, ce qui empêche les appels.

`MARKETSTACK_SYMBOL_MAP` est un objet JSON explicite, par exemple `{"ASML.AS":"<ticker Marketstack vérifié>"}`. Vérifier chaque ticker et sa place dans le catalogue Marketstack v2 : les suffixes Yahoo ne sont pas repris automatiquement et la couverture dépend de l’abonnement. `MARKETSTACK_EXCHANGE_MAP` permet de préciser le MIC par symbole, par exemple `{"ASML.AS":"XAMS"}` si c’est bien la place recherchée. Une correspondance manquante n’est pas remplacée.

Le compteur mensuel est conservé dans le volume `marketstack_data` et réserve une requête avant chaque appel, y compris si le fournisseur renvoie une erreur. Les appels sont espacés d’au moins une seconde. Avec 20 actifs, prévoir environ **400 à 460 requêtes par mois** pour la collecte des jours de bourse, en plus de l’import initial et des éventuels rattrapages. En cas de limite atteinte, de HTTP 429 ou d’erreur globale du fournisseur, le lot s’arrête sans relance immédiate. Après rétablissement du quota, redémarrer le backend pour reprendre un import initial inachevé.

## Traitement quotidien à 08 h (Europe/Paris)

Le backend doit tourner à 08 h. Chaque exécution suit cet ordre :

1. **Collecte** : récupérer en base les cours manquants jusqu’à la veille ouvrée (le lundi, jusqu’au vendredi). Le week-end, aucun cours du samedi ou du dimanche n’est demandé et aucune prévision n’est émise.
2. **Évaluation** : dès que la clôture d’une séance prévue est disponible, calculer son rendement par rapport à la clôture de référence archivée avec la prévision. Le score réel est `50 + 10 × rendement en %`, borné à `[0, 100]`. Par exemple, `+2 %` donne `70/100`. L’écart enregistré est `score réel − score prévu` (en points). Une prévision sans clôture cible reste non évaluée ; les exécutions suivantes réévaluent les prévisions en attente lorsque la clôture arrive.
3. **Prévision** : pour chaque action ou ETF éligible, envoyer au modèle au plus 21 séances OHLCV Marketstack et 12 titres/résumés Yahoo Finance publiés entre 18 h de la séance précédente et 08 h inclus. Le modèle renvoie un score sur le même barème et une explication courte. Avec un service IA externe, ces entrées lui sont transmises. Si le flux fonctionne mais ne renvoie aucun article, le modèle utilise les cours seuls. Un flux en erreur, une clôture manquante ou une réponse IA invalide ne produit aucune note de remplacement.

Le modèle doit répondre avant 09 h ; passé ce créneau, seuls la collecte et le bilan peuvent être rattrapés. Le calendrier connaît les week-ends, pas les jours fériés de chaque bourse : il peut y avoir une prévision sans séance réelle, ou une prévision absente le lendemain d’un jour férié. Une prévision et son résultat ne sont insérés qu’une fois par symbole et séance. Le score est un rendement normalisé, pas une probabilité ni un conseil.

Dans l’interface, sélectionner la séance pour afficher la prévision, le score réel et leur écart. Le bouton **Relancer le traitement de 08 h** appelle `POST /api/workflow/daily`, avec les mêmes règles horaires. **Actualiser les cours** appelle `POST /api/data/refresh` sans calcul de score ; `?from=AAAA-MM-JJ&through=AAAA-MM-JJ` permet de demander un import daté. Les anciens modèles (rendements en %) restent consultables séparément et ne font plus partie de la tâche automatique.

## Vérifications

Dans `backend`, lancer `mvn test`. Dans `market-data`, lancer `python -m unittest -v`. Dans `frontend`, lancer `npm run typecheck` puis `npm run build`.
