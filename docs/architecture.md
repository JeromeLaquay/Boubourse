# Architecture de Boubourse

Cette page décrit le comportement défini par le dépôt, pas une architecture cible. Les tables et routes ci-dessous sont référencées dans les migrations et le code applicatif. La procédure de démarrage détaillée reste dans le [README](../README.md).

Pour mettre cette documentation à jour après un changement, utiliser le [skill Copilot de maintenance documentaire](../.github/skills/maintain-boubourse-docs/SKILL.md). Il exige de vérifier les sources citées et les liens avant d’affirmer ou de modifier un comportement.

## Vue d’ensemble

Boubourse est une application expérimentale de suivi de cours et de prévisions quotidiennes pour un univers fixe de 12 actions et 8 ETF. Le navigateur consomme une API Spring Boot; celle-ci conserve cours, prévisions et résultats dans PostgreSQL, et délègue la collecte des cours et des actualités à un service Python. Un fournisseur IA compatible avec Chat Completions peut être configuré pour les prévisions quotidiennes. L’application n’émet ni recommandation financière ni ordre de bourse.

```mermaid
flowchart LR
    U[Utilisateur] -->|actions et filtres| UI[Frontend Nuxt / Vue]
    UI -->|HTTP /api| API[API Spring Boot]
    API -->|lectures et écritures| DB[(PostgreSQL)]
    API -->|OHLCV et actualités| MD[Service FastAPI]
    MD -->|EOD avec clé serveur| MS[Marketstack v2]
    MS -->|cours et statut de réponse| MD
    MD -->|titres et résumés| YF[Yahoo Finance via yfinance]
    YF -->|articles et métadonnées| MD
    API -->|score, cours et actualités retenues| AI[Fournisseur IA compatible Chat Completions]
    AI -->|score et explication JSON| API
    MD -->|compteur de quota mensuel| Q[(SQLite dans le volume marketstack_data)]
    DB -->|résultats des requêtes| API
    API -->|réponses HTTP JSON| UI
```

Le service de données conserve le compteur mensuel Marketstack dans son volume Docker SQLite; il ne s’agit pas d’une table PostgreSQL. L’URL et la clé du fournisseur IA sont configurées côté backend, et non dans le navigateur.

## Flux et responsabilités

### Entrées et sorties externes

| Système | Échange vérifié | Composant et limites |
|---|---|---|
| Navigateur | Le frontend lit le tableau de bord, les scores, les métriques et l’historique; ses actions déclenchent des `POST` sur l’API. | `frontend/pages/index.vue`; adresse configurable par `NUXT_PUBLIC_API_BASE`. |
| Marketstack v2 | Le service Python demande les clôtures EOD pour un ticker configuré explicitement. Les données validées retournent via l’API interne puis sont archivées par le backend. | `market-data/main.py`; endpoint fournisseur `/v2/eod`; variable `MARKETSTACK_API_KEY`. Aucun équivalent ticker n’est deviné. |
| Yahoo Finance | Le service Python lit les actualités du symbole et renvoie titres, résumés et métadonnées à l’API interne. | `market-data/main.py`, via `yfinance`; fenêtre filtrée par publication. Ce flux alimente les scores historiques et les entrées de prévision IA. |
| Fournisseur IA configurable | Le backend envoie une requête `POST .../chat/completions` comprenant le modèle, les informations de l’actif, des OHLCV récents et les titres/résumés retenus; il attend un score et une explication en JSON. | `backend/src/main/java/fr/boubourse/service/AiForecastClient.java`; `AI_FORECAST_BASE_URL`, `AI_FORECAST_MODEL` et, si nécessaire, `AI_FORECAST_API_KEY`. La clé est envoyée comme Bearer token quand elle est renseignée. |
| PostgreSQL | Le backend persiste l’univers, les imports, les cours, les snapshots, les prévisions IA et leurs résultats. | Flyway applique les migrations `backend/src/main/resources/db/migration`. |

Les appels au fournisseur IA transmettent les champs de marché et les données éditoriales précités à l’URL configurée. Si cette URL pointe vers un service externe, ces éléments quittent l’environnement local. En mode démo du frontend, aucun appel à l’API n’est effectué.

Le dépôt ne fournit pas les valeurs réelles des mappings Marketstack: `.env.example` laisse `MARKETSTACK_SYMBOL_MAP` vide et le mapping doit être validé pour le compte et la place utilisés. La disponibilité, la couverture et les quotas des fournisseurs dépendent de leur configuration et de leur abonnement.

### Coordination interne

```mermaid
flowchart TB
    PAGE[Page Nuxt index.vue] --> CTRL[BoubourseController]
    CTRL --> QUERY[MarketQueryService]
    CTRL --> COMMAND[MarketCommandService]
    CTRL --> DAILY[DailyMarketWorkflow]
    SCHEDULE[MarketSchedule · 08:00 Europe/Paris] --> DAILY
    QUERY --> MARKET_REPO[BoubourseRepository]
    QUERY --> SCORE_REPO[ScoreRepository]
    QUERY --> AI_REPO[AiScoreRepository]
    COMMAND --> MARKET_REPO
    COMMAND --> SCORE_REPO
    DAILY --> COMMAND
    DAILY --> MARKET_REPO
    DAILY --> SCORE_REPO
    DAILY --> AI_REPO
    DAILY --> CLIENT[MarketDataClient]
    CLIENT --> PY[Service Python]
    DAILY --> FORECAST[AiForecastClient]
    MARKET_REPO --> DB[(PostgreSQL)]
    SCORE_REPO --> DB
    AI_REPO --> DB
```

- `BoubourseController` expose les routes `/api`; `MarketQueryService` compose les réponses de lecture.
- `MarketCommandService` initialise l’univers, collecte et archive les cours, et gère les anciens snapshots 18 h / 08 h / réalisé. `DailyMarketWorkflow` orchestre la collecte quotidienne, l’évaluation des prévisions IA en attente et les nouvelles prévisions.
- `MarketDataClient` appelle le service Python. Celui-ci est le seul composant qui appelle Marketstack et Yahoo Finance.
- `AiForecastClient` appelle le fournisseur IA configuré. Les réponses sont validées avant l’insertion.
- `BoubourseRepository`, `ScoreRepository` et `AiScoreRepository` lisent ou écrivent PostgreSQL avec JDBC.
- `MarketSchedule` appelle `DailyMarketWorkflow` à 08 h, heure `Europe/Paris`; `POST /api/workflow/daily` déclenche le même flux.

### Traitement quotidien

Le job est configuré par `@Scheduled(cron = "${boubourse.market-data.daily-cron:0 0 8 * * *}", zone = "Europe/Paris")`. Il suit cet ordre:

1. Récupérer les clôtures Marketstack manquantes jusqu’au dernier jour ouvré antérieur.
2. Évaluer les prévisions IA en attente dès que la clôture Marketstack de leur séance cible existe. Le score observé est `50 + 10 × rendement (%)`, borné entre 0 et 100; l’écart est `score réel − score prévu`.
3. En semaine et entre 08 h inclus et 09 h exclu, prévoir chaque actif sans prévision archivée si sa dernière clôture correspond à la séance attendue. Le backend envoie au plus 21 séances de cours et 12 articles publiés après 18 h de la séance précédente et jusqu’à 08 h inclus.

Une réponse d’actualités en erreur, une clôture manquante ou une réponse IA invalide ne crée pas de score de remplacement. Une réponse d’actualités réussie sans article peut être envoyée avec les seuls cours. Les contraintes d’unicité en base empêchent de créer plus d’une prévision et d’un résultat IA par symbole et séance.

Le calendrier saute les week-ends mais ne connaît pas les jours fériés propres aux places boursières. Il ne garantit donc pas qu’une séance existe pour chaque date cible. Les anciens scores (modèle de rendement du soir, ajustement local du matin et score réalisé) restent consultables et déclenchables séparément; ils ne constituent pas le flux de prévision IA quotidien.

## Base de données

PostgreSQL 16 est initialisé par Flyway. Les fichiers `V1__init.sql`, `V2__yahoo_market_workflow.sql` et `V3__marketstack_history_and_ai_scores.sql` sont la source de vérité du schéma.

### Entités et relations

```mermaid
erDiagram
    ASSETS ||--o{ FETCH_RUNS : "symbole"
    ASSETS ||--o{ MARKET_BARS : "symbole"
    FETCH_RUNS ||--o{ MARKET_BARS : "fetch_id"
    ASSETS ||--o{ MARKETSTACK_IMPORT_PROGRESS : "symbole"

    ASSETS ||--o{ DAILY_FORECASTS : "symbole"
    DAILY_FORECASTS ||--o| DAILY_OUTCOMES : "forecast_id"
    ASSETS ||--o{ NEWS_ARTICLES : "symbole"
    ASSETS ||--o{ SCORE_SNAPSHOTS : "symbole"
    SCORE_SNAPSHOTS ||--o{ SCORE_SNAPSHOT_NEWS : "snapshot_id"
    NEWS_ARTICLES ||--o{ SCORE_SNAPSHOT_NEWS : "article_id"
    ASSETS ||--o{ AI_DAILY_FORECASTS : "symbole"
    AI_DAILY_FORECASTS ||--o| AI_DAILY_OUTCOMES : "symbole et séance"
```

`MARKETSTACK_BOOTSTRAPS` conserve la date de fin cible associée à un début d’import; `MARKETSTACK_IMPORT_PROGRESS` conserve la progression par symbole et date de début. Ces deux tables partagent la date de début par convention applicative, sans clé étrangère entre elles.

| Table | Rôle et contraintes principales |
|---|---|
| `assets` | Univers: `symbol` (PK), nom, type (`ACTION`/`ETF`), ordre d’affichage, actif, devise de cotation. L’ordre est unique parmi les actifs actifs. |
| `fetch_runs` | Journal des appels/collectes par symbole: horodatage, date de séance éventuelle, source, réponse JSONB, succès et message. Référence `assets`. |
| `market_bars` | Cours OHLCV par symbole et séance (PK composite); référence `assets` et le `fetch_runs` qui a fourni le cours. |
| `marketstack_bootstraps` | `history_start` (PK) et `target_through`: borne de fin persistée pour l’import historique correspondant. |
| `marketstack_import_progress` | Progression d’import par `(symbol, history_start)` (PK), avec `imported_through`; référence `assets`. |
| `daily_forecasts` | Prévisions historiques de rendement, référence de cours, modèle et cutoff. Unicité `(symbol, forecast_date)`; trigger d’immutabilité après archivage. |
| `daily_outcomes` | Rendement observé, erreur, direction correcte, date de règlement et source pour une prévision; `forecast_id` est PK et FK. |
| `news_articles` | Actualités archivées par symbole: titre, résumé, éditeur, URL, dates, source et sentiment/version. Unicité `(symbol, article_key)`; sentiment limité à `[-1, 1]`; archivage immuable. |
| `score_snapshots` | Anciens scores numérotés 1, 2 ou 3, références, modèle, cutoff et informations d’ajustement d’actualité. Unicité `(symbol, target_session_date, score_number)`; contraintes temporelles et trigger d’immutabilité. |
| `score_snapshot_news` | Relation plusieurs-à-plusieurs entre un snapshot et ses actualités; PK composite et trigger d’immutabilité. |
| `ai_daily_forecasts` | Prévision IA: score borné `[0, 100]`, référence, date de cutoff, nombre d’articles, modèle et explication. PK `(symbol, target_session_date)`. |
| `ai_daily_outcomes` | Rendement/score réel, écart et date de règlement; PK `(symbol, target_session_date)` et FK vers `ai_daily_forecasts`. |

Les tables `daily_forecasts` et `daily_outcomes` appartiennent au modèle historique conservé dans le dépôt. Le flux IA courant utilise `ai_daily_forecasts` / `ai_daily_outcomes`; les scores historiques de l’interface utilisent `score_snapshots`, `news_articles` et `score_snapshot_news`.

Le service Python maintient en plus `marketstack_monthly_usage` dans un fichier SQLite sous `/data/marketstack_usage.sqlite3`. Ce stockage de quota est indépendant de PostgreSQL et est conservé par le volume Compose `marketstack_data`.

## API

### API Spring (`http://localhost:8080/api`)

Les routes sont définies dans `BoubourseController.java`; les formes des réponses sont dans `ApiModels.java`. Les paramètres de date sont des dates ISO (`AAAA-MM-JJ`).

| Méthode et route | Fonction |
|---|---|
| `GET /api/dashboard` | Univers actif, dernière clôture connue et état de collecte, prochaine cible, fournisseur et fuseau. |
| `GET /api/scores?date=` | Snapshots historiques et prévisions/résultats IA pour la séance; sans date, utilise la cible courante. |
| `GET /api/metrics?symbol=` | Métriques d’évaluation des anciens scores historiques; symbole facultatif. |
| `GET /api/history/{symbol}` | Cours, historique des scores/snapshots et métriques d’un actif connu; symbole inconnu: HTTP 404. |
| `POST /api/data/refresh?from=&through=` | Collecte des cours jusqu’à `through` (dernière séance achevée par défaut); `through` futur ou `from > through`: HTTP 400. |
| `POST /api/workflow/daily` | Collecte, évaluation des prévisions IA et prévisions de la séance selon les règles de temps et de disponibilité. |
| `POST /api/scores/evening?date=` | Crée l’ancien score du soir pour la date cible. `date` est requise. |
| `POST /api/workflow/evening?date=` | Collecte, crée le score réalisé de la date, puis le score historique du soir pour le prochain jour ouvré; sans date, utilise aujourd’hui. |
| `POST /api/workflow/morning?date=` | Crée l’ancien score du matin; sans date, utilise aujourd’hui. |
| `POST /api/scores/realized?date=` | Crée l’ancien score réalisé; sans date, utilise aujourd’hui. |

### Service Python (`http://localhost:8001`)

Ces routes sont définies dans `market-data/main.py` et sont appelées par le backend; elles ne sont pas les routes publiques du frontend.

| Méthode et route | Fonction |
|---|---|
| `GET /health` | Contrôle de santé du service (`{"status":"ok"}`). |
| `GET /symbols` | Liste des symboles supportés par le code. |
| `GET /ohlcv/{symbol}?start=&end=` | Demande OHLCV Marketstack pour une période de 1 à 1 000 jours calendaires; le ticker et le MIC sont configurés explicitement. |
| `GET /news/{symbol}?after=&before=` | Actualités Yahoo Finance publiées dans la fenêtre `(after, before]`. |

Les ports exposés par Compose sont 8080 pour Spring, 8001 (conteneur 8000) pour FastAPI et 5432 pour PostgreSQL. Le frontend de développement est lancé séparément sur le port 3000.

## Interface

L’application Nuxt ne déclare qu’une page (`frontend/pages/index.vue`):

- Le tableau de bord réel présente les 20 actifs, leurs derniers cours et états, les prévisions IA de la séance sélectionnée, leurs scores observés/écarts, ainsi que l’historique des modèles classiques et les métriques lorsqu’elles existent.
- Les boutons déclenchent la collecte (`POST /api/data/refresh`) et le traitement quotidien (`POST /api/workflow/daily`). Les actions historiques appellent les routes score du soir et du matin.
- Cliquer un actif charge son historique (`GET /api/history/{symbol}`); choisir une date actualise la liste des scores.
- Le mode « démo fictive » affiche des exemples statiques, les marque explicitement comme fictifs et désactive les appels API. Ces exemples ne sont pas persistés.

Le point d’entrée Vue est `frontend/app.vue`, la configuration Nuxt et l’URL API par défaut sont dans `frontend/nuxt.config.ts`, et les styles dans `frontend/assets/main.css`.

## Configuration et exploitation

Le détail reproductible des prérequis, commandes, variables et quotas est maintenu dans le [README](../README.md) et `.env.example`. Repères vérifiés:

- `compose.yaml` lance `db` (PostgreSQL 16), `market-data` (FastAPI) et `backend` (Spring Boot), avec volumes persistants `postgres_data` et `marketstack_data`.
- Le backend applique les migrations Flyway puis initialise l’univers fixe. `MARKETSTACK_HISTORY_START` active un import historique initial reprenable; sans valeur, le démarrage ne déclenche pas cet import.
- Le service de marché exige un `MARKETSTACK_SYMBOL_MAP` explicite. Le quota mensuel est désactivé si `MARKETSTACK_MONTHLY_REQUEST_LIMIT` vaut 0 (valeur par défaut); il réserve une requête avant appel.
- Le fournisseur IA est facultatif. Renseigner une base compatible Chat Completions et un modèle pour activer les prévisions; la clé est facultative si le fournisseur choisi n’en exige pas.
- Le frontend utilise `http://localhost:8080/api` par défaut. Son endpoint peut être remplacé avec `NUXT_PUBLIC_API_BASE`.
- Le backend autorise les origines CORS fournies par `FRONTEND_ORIGIN` sur `/api/**`, pour les méthodes `GET` et `POST`; la valeur Compose par défaut est `http://localhost:3000`.
- Les commandes de démarrage et d’arrêt et la configuration complète sont dans le [guide de démarrage du README](../README.md).

## Validation et maintenance

Les commandes de vérification documentées par le dépôt sont:

```sh
# Depuis backend/
mvn test

# Depuis market-data/
python -m unittest -v

# Depuis frontend/
npm run typecheck
npm run build
```

Lors d’une modification documentaire, consulter les migrations pour la base, le contrôleur et les modèles pour l’API, les routes Python pour le service de marché, et les pages/composants/configurations pour l’interface et le déploiement. Garder les exemples cohérents avec le code et `.env.example`; ne jamais substituer une hypothèse aux flux absents ou aux valeurs qui ne sont pas versionnées. Le guide de mise à jour est le [skill Copilot du dépôt](../.github/skills/maintain-boubourse-docs/SKILL.md).

### Fichiers de référence

| Sujet | Sources à vérifier |
|---|---|
| API Spring et DTO | `backend/src/main/java/fr/boubourse/api/BoubourseController.java`, `ApiModels.java` |
| Workflows et planification | `backend/src/main/java/fr/boubourse/service/DailyMarketWorkflow.java`, `MarketCommandService.java`, `MarketSchedule.java`, `MarketDates.java` |
| Clients externes | `backend/src/main/java/fr/boubourse/service/MarketDataClient.java`, `AiForecastClient.java`, `market-data/main.py` |
| Lectures et écritures | `backend/src/main/java/fr/boubourse/service/MarketQueryService.java`, `backend/src/main/java/fr/boubourse/repository/` |
| Modèle PostgreSQL | `backend/src/main/resources/db/migration/V1__init.sql`, `V2__yahoo_market_workflow.sql`, `V3__marketstack_history_and_ai_scores.sql` |
| Frontend | `frontend/pages/index.vue`, `frontend/app.vue`, `frontend/nuxt.config.ts`, `frontend/assets/main.css` |
| Configuration et exécution | `compose.yaml`, `.env.example`, `backend/src/main/resources/application.yml`, `backend/Dockerfile`, `market-data/Dockerfile` |
| Validation | `backend/src/test/`, `market-data/test_main.py`, `frontend/package.json` |

## Limites et informations non versionnées

- Les jours fériés et calendriers de séance propres aux places ne sont pas modélisés; seules les fins de semaine sont exclues par le calcul des dates.
- Les mappings Marketstack, les secrets, le quota souscrit, le fournisseur/modèle IA effectivement utilisés et leurs conditions sont des paramètres d’exécution, pas des valeurs définies dans Git.
- Le fournisseur Yahoo est accédé par `yfinance`; le dépôt ne définit pas de contrat fournisseur versionné pour son contenu éditorial.
- Le dépôt ne contient pas de documentation d’API OpenAPI dédiée; les routes et leurs DTO sont définis dans le code Java/Python.
- Les routes du contrôleur Spring n’exposent pas de mécanisme d’authentification dans les définitions de ce dépôt. Le mode d’accès réseau doit donc être évalué selon le déploiement réel.
- Le conteneur backend dépend de la santé de PostgreSQL et du service Python; aucun endpoint `/health` backend n’est défini ici.
