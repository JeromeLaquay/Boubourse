<script setup lang="ts">
interface Asset {
  symbol: string
  name: string
  type: 'ACTION' | 'ETF'
  displayOrder: number
  currency: string
}

interface DashboardAsset {
  asset: Asset
  latestClose: number | null
  latestSessionDate: string | null
  status: string
  message: string
}

interface Dashboard {
  assets: DashboardAsset[]
  nextTargetSessionDate: string
  provider: string
  scheduleZone: string
}

interface ScoreSnapshot {
  id: string
  symbol: string
  targetSessionDate: string
  scoreNumber: number
  returnPercent: number
  referenceSessionDate: string
  referenceClose: number
  computedAt: string
  modelVersion: string
  trainingCutoffDate: string | null
  newsAdjustment: number
  newsStatus: string
  statusMessage: string
  source: string
}

interface NewsArticle {
  id: string
  title: string
  summary: string | null
  publisher: string | null
  url: string | null
  publishedAt: string
  source: string
  sentimentScore: number
  sentimentModelVersion: string
}

interface ScoreRow {
  asset: Asset
  targetSessionDate: string
  evening: ScoreSnapshot | null
  morning: ScoreSnapshot | null
  realized: ScoreSnapshot | null
  morningError: number | null
  eveningError: number | null
  overnightRevision: number | null
  newsArticles: NewsArticle[]
  aiScore: AiScore | null
}

interface AiScore {
  predictedScore: number
  actualReturnPercent: number | null
  actualScore: number | null
  scoreError: number | null
  model: string
  explanation: string
  newsCount: number
}

interface HorizonMetrics {
  observations: number
  mae: number | null
  rmse: number | null
  directionAccuracy: number | null
  zeroBaselineMae: number | null
  zeroBaselineRmse: number | null
}

interface EvaluationSummary {
  evening: HorizonMetrics
  morning: HorizonMetrics
}

interface History {
  symbol: string
  bars: Array<{ sessionDate: string; close: number; source: string }>
  scores: ScoreRow[]
  metrics: EvaluationSummary
}

interface DemoAsset {
  symbol: string
  name: string
  type: Asset['type']
  currency: string
  latestClose: number
  predictedReturn: number
}

interface DemoForecast {
  symbol: string
  score1: number
  score2: number
  score3: number
  morningError: number
  eveningError: number
  overnightRevision: number
}

interface DemoMetrics {
  sampleCount: number
  mae: number
  rmse: number
  directionAccuracy: number
  zeroBaselineMae: number
  zeroBaselineRmse: number
}

const config = useRuntimeConfig()
const apiBase = String(config.public.apiBase)
const demoMode = ref(false)
const dashboard = ref<Dashboard | null>(null)
const scores = ref<ScoreRow[]>([])
const metrics = ref<EvaluationSummary | null>(null)
const history = ref<History | null>(null)
const selectedSymbol = ref('')
const selectedDate = ref('')
const busy = ref(false)
const loading = ref(false)
const errorMessage = ref('')
const notice = ref('')

const demoSessionDate = '2026-12-08'
const demoForecastDate = '2026-12-09'
const demoAssets: DemoAsset[] = [
  { symbol: 'ASML.AS', name: 'ASML', type: 'ACTION', currency: 'EUR', latestClose: 1118.50, predictedReturn: 0.42 },
  { symbol: 'SAP.DE', name: 'SAP', type: 'ACTION', currency: 'EUR', latestClose: 208.40, predictedReturn: -0.08 },
  { symbol: 'SIE.DE', name: 'Siemens', type: 'ACTION', currency: 'EUR', latestClose: 231.75, predictedReturn: 0.55 },
  { symbol: 'MC.PA', name: 'LVMH', type: 'ACTION', currency: 'EUR', latestClose: 621.30, predictedReturn: 0.18 },
  { symbol: 'OR.PA', name: "L'Oréal", type: 'ACTION', currency: 'EUR', latestClose: 412.60, predictedReturn: -0.14 },
  { symbol: 'TTE.PA', name: 'TotalEnergies', type: 'ACTION', currency: 'EUR', latestClose: 60.15, predictedReturn: 0.27 },
  { symbol: 'SU.PA', name: 'Schneider Electric', type: 'ACTION', currency: 'EUR', latestClose: 244.80, predictedReturn: -0.36 },
  { symbol: 'SAN.PA', name: 'Sanofi', type: 'ACTION', currency: 'EUR', latestClose: 80.32, predictedReturn: 0.11 },
  { symbol: 'AIR.PA', name: 'Airbus', type: 'ACTION', currency: 'EUR', latestClose: 181.45, predictedReturn: 0.33 },
  { symbol: 'RMS.PA', name: 'Hermès', type: 'ACTION', currency: 'EUR', latestClose: 2145.00, predictedReturn: 0.21 },
  { symbol: 'NESN.SW', name: 'Nestlé', type: 'ACTION', currency: 'CHF', latestClose: 82.40, predictedReturn: 0.09 },
  { symbol: 'AZN.L', name: 'AstraZeneca', type: 'ACTION', currency: 'GBX', latestClose: 12150, predictedReturn: -0.05 },
  { symbol: 'EXSA.DE', name: 'iShares STOXX Europe 600', type: 'ETF', currency: 'EUR', latestClose: 57.42, predictedReturn: 0.16 },
  { symbol: 'EUNK.DE', name: 'iShares Core MSCI Europe', type: 'ETF', currency: 'EUR', latestClose: 99.85, predictedReturn: 0.24 },
  { symbol: 'EXS1.DE', name: 'iShares Core DAX', type: 'ETF', currency: 'EUR', latestClose: 231.60, predictedReturn: 0.07 },
  { symbol: 'MEUD.PA', name: 'Amundi MSCI Europe', type: 'ETF', currency: 'EUR', latestClose: 32.20, predictedReturn: -0.12 },
  { symbol: 'EXV1.DE', name: 'iShares STOXX Europe 600 sector ETF', type: 'ETF', currency: 'EUR', latestClose: 24.15, predictedReturn: 0.29 },
  { symbol: 'EXV3.DE', name: 'iShares STOXX Europe 600 sector ETF', type: 'ETF', currency: 'EUR', latestClose: 58.90, predictedReturn: 0.04 },
  { symbol: 'EXV4.DE', name: 'iShares STOXX Europe 600 sector ETF', type: 'ETF', currency: 'EUR', latestClose: 59.80, predictedReturn: -0.19 },
  { symbol: 'EXV6.DE', name: 'iShares STOXX Europe 600 sector ETF', type: 'ETF', currency: 'EUR', latestClose: 19.30, predictedReturn: 0.13 },
]
const demoForecasts: DemoForecast[] = [
  { symbol: 'ASML.AS', score1: 0.42, score2: 0.50, score3: 0.31, morningError: -0.19, eveningError: -0.11, overnightRevision: 0.08 },
  { symbol: 'SAP.DE', score1: -0.08, score2: 0.02, score3: 0.16, morningError: 0.14, eveningError: 0.24, overnightRevision: 0.10 },
  { symbol: 'MC.PA', score1: 0.55, score2: 0.62, score3: 0.72, morningError: 0.10, eveningError: 0.17, overnightRevision: 0.07 },
  { symbol: 'EXSA.DE', score1: 0.16, score2: 0.13, score3: 0.04, morningError: -0.09, eveningError: -0.12, overnightRevision: -0.03 },
  { symbol: 'AZN.L', score1: -0.05, score2: -0.13, score3: -0.22, morningError: -0.09, eveningError: -0.17, overnightRevision: -0.08 },
]
const demoMetrics: DemoMetrics = {
  sampleCount: 24,
  mae: 0.61,
  rmse: 0.83,
  directionAccuracy: 58.3,
  zeroBaselineMae: 0.68,
  zeroBaselineRmse: 0.91,
}

const formatter = new Intl.NumberFormat('fr-FR', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const percent = (value: number | null | undefined) => value == null ? '—' : `${formatter.format(value)} %`
const scoreOn100 = (value: number | null | undefined) => value == null ? '—' : `${formatter.format(value)} / 100`
const points = (value: number | null | undefined) => value == null ? '—' : `${value > 0 ? '+' : ''}${formatter.format(value)} pts`
const price = (value: number | null | undefined, currency = 'EUR') => {
  if (value == null) return '—'
  const label = currency === 'EUR' ? '€' : currency === 'GBX' ? 'GBp' : currency
  return currency === 'CHF' ? `CHF ${formatter.format(value)}` : `${formatter.format(value)} ${label}`
}
const currencyForSymbol = (symbol: string) => symbol.endsWith('.SW') ? 'CHF' : symbol.endsWith('.L') ? 'GBX' : 'EUR'
const prettyDate = (value: string | null | undefined) => value
  ? new Intl.DateTimeFormat('fr-FR', { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date(`${value.slice(0, 10)}T12:00:00Z`))
  : '—'
const signedClass = (value: number | null | undefined) => value == null ? '' : value > 0 ? 'positive' : value < 0 ? 'negative' : ''
const safeNewsUrl = (value: string | null) => value?.startsWith('https://') ? value : null

async function api<T>(path: string, options?: { method?: 'GET' | 'POST' }) {
  return await $fetch<T>(`${apiBase}${path}`, options)
}

async function loadDashboard() {
  dashboard.value = await api<Dashboard>('/dashboard')
  if (!selectedDate.value) selectedDate.value = dashboard.value.nextTargetSessionDate
}

async function loadScores() {
  if (!selectedDate.value) return
  scores.value = await api<ScoreRow[]>(`/scores?date=${encodeURIComponent(selectedDate.value)}`)
}

async function loadMetrics() {
  metrics.value = await api<EvaluationSummary>('/metrics')
}

async function reload() {
  errorMessage.value = ''
  loading.value = true
  try {
    await loadDashboard()
    await Promise.all([loadScores(), loadMetrics()])
  } catch {
    errorMessage.value = 'Impossible de joindre le backend. Vérifie que Docker Compose est démarré sur le port 8080.'
  } finally {
    loading.value = false
  }
}

async function runAction(action: 'refresh' | 'daily' | 'evening' | 'morning') {
  if (demoMode.value) return
  busy.value = true
  errorMessage.value = ''
  notice.value = ''
  try {
    if (action === 'refresh') {
      const result = await api<{
        completed: number
        failed: number
        skipped: number
        stoppedEarly: boolean
        stopReason: string | null
        results: Array<{ symbol: string; success: boolean; skipped: boolean; message: string }>
      }>('/data/refresh', { method: 'POST' })
      const details = result.results.filter(item => !item.success && !item.skipped)
        .map(item => `${item.symbol}: ${item.message}`).join(' · ')
      const stopped = result.stoppedEarly
        ? ` Collecte arrêtée : ${result.stopReason ?? 'erreur du fournisseur'}; les symboles suivants n’ont pas été interrogés.`
        : ''
      notice.value = `${result.completed} série(s) mise(s) à jour, ${result.failed} erreur(s), ${result.skipped} ignorée(s).${stopped}${details ? ` ${details}` : ''}`
    } else if (action === 'daily') {
      const result = await api<{
        evaluated: number
        predicted: number
        alreadyPredicted: number
        missingPrices: number
        failed: number
        forecastStatus: string
        refresh: { failed: number; stopReason: string | null }
      }>('/workflow/daily', { method: 'POST' })
      const statuses: Record<string, string> = {
        AI_NOT_CONFIGURED: 'Le modèle IA n’est pas configuré.',
        OUTSIDE_FORECAST_WINDOW: 'Les prévisions sont réservées à la plage 08 h–09 h (Paris).',
        NO_WEEKDAY_SESSION: 'Pas de prévision le week-end.',
      }
      notice.value = `${result.evaluated} écart(s) calculé(s), ${result.predicted} prévision(s) créée(s), ${result.alreadyPredicted} déjà présente(s), ${result.missingPrices} sans clôture, ${result.failed} erreur(s) de prévision et ${result.refresh.failed} erreur(s) de collecte.`
      if (statuses[result.forecastStatus]) notice.value += ` ${statuses[result.forecastStatus]}`
      if (result.refresh.stopReason) notice.value += ` Collecte interrompue : ${result.refresh.stopReason}`
    } else if (action === 'evening') {
      const targetDate = selectedDate.value || dashboard.value?.nextTargetSessionDate
      if (!targetDate) return
      const created = await api<number>(
        `/scores/evening?date=${encodeURIComponent(targetDate)}`, { method: 'POST' },
      )
      notice.value = `Score du soir archivé pour ${prettyDate(targetDate)} : ${created} actif(s), calculé(s) depuis les OHLCV en cache.`
    } else {
      const targetDate = selectedDate.value || dashboard.value?.nextTargetSessionDate
      if (!targetDate) return
      const result = await api<{ adjusted: number; unchanged: number; skipped: number; failed: number }>(
        `/workflow/morning?date=${encodeURIComponent(targetDate)}`, { method: 'POST' },
      )
      notice.value = `Score du matin ${prettyDate(targetDate)} : ${result.adjusted} ajusté(s), ${result.unchanged} inchangé(s), ${result.skipped} sans score du soir, ${result.failed} erreur(s).`
    }
    await reload()
    if (selectedSymbol.value) await showHistory(selectedSymbol.value)
  } catch {
    errorMessage.value = 'L’opération a échoué. Vérifie le backend et les détails de collecte affichés.'
  } finally {
    busy.value = false
  }
}

async function showHistory(symbol: string) {
  if (demoMode.value) return
  selectedSymbol.value = symbol
  history.value = null
  try {
    history.value = await api<History>(`/history/${encodeURIComponent(symbol)}`)
  } catch {
    errorMessage.value = `Impossible de charger l’historique de ${symbol}.`
  }
}

function handleDemoModeChange() {
  selectedSymbol.value = ''
  history.value = null
  errorMessage.value = ''
  notice.value = ''
  if (!demoMode.value) void reload()
}

watch(selectedDate, async () => {
  if (demoMode.value || !selectedDate.value || loading.value) return
  try {
    await loadScores()
  } catch {
    errorMessage.value = 'Impossible de charger les scores pour cette date.'
  }
})

onMounted(() => {
  if (!demoMode.value) void reload()
})
</script>

<template>
  <main class="shell">
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark">b</div>
        <div>
          <h1>Boubourse</h1>
          <p>Suivi expérimental des marchés</p>
        </div>
      </div>
      <div class="topbar-controls">
        <label class="demo-toggle">
          <input v-model="demoMode" type="checkbox" :disabled="busy" @change="handleDemoModeChange">
          <span>Mode démo fictive</span>
        </label>
        <div class="market-tag">Univers fixe · 20 actifs</div>
      </div>
    </header>

    <aside v-if="demoMode" class="demo-banner" role="status">
      <strong>MODE DÉMONSTRATION — DONNÉES ENTIÈREMENT FICTIVES</strong>
      <span>Ces exemples sont uniquement visuels : ils ne viennent pas du marché, ne sont ni enregistrés ni utilisés pour prévoir ou évaluer. Aucun appel API n’est effectué en mode démo.</span>
    </aside>

    <section class="intro">
      <div>
        <span class="eyebrow">Marchés européens · Europe/Paris</span>
        <h2>Observer. Prévoir. Comparer.</h2>
        <p>Cours de clôture, prévisions IA sur 100 et mesure des écarts.</p>
      </div>
      <div class="actions">
        <button class="button" :disabled="busy || demoMode" @click="runAction('refresh')">Actualiser les cours</button>
        <button class="button primary" :disabled="busy || demoMode" @click="runAction('daily')">Relancer le traitement de 08 h</button>
      </div>
    </section>

    <div v-if="!demoMode && errorMessage" class="alert error" role="alert">{{ errorMessage }}</div>
    <div v-if="!demoMode && notice" class="alert success" role="status">{{ notice }}</div>

    <template v-if="demoMode">
      <section class="summary-grid">
        <article class="summary-card">
          <span class="label">Actifs affichés</span>
          <strong class="value">{{ demoAssets.length }}</strong>
          <span class="sub">Univers d’exemple · fictif</span>
        </article>
        <article class="summary-card">
          <span class="label">Séance d’exemple</span>
          <strong class="value">{{ prettyDate(demoSessionDate) }}</strong>
          <span class="sub">Date fictive</span>
        </article>
        <article class="summary-card">
          <span class="label">Fournisseur réel</span>
          <strong class="value">Aucun</strong>
          <span class="sub">Mode démo · aucun appel API</span>
        </article>
        <article class="summary-card">
          <span class="label">Échantillons fictifs</span>
          <strong class="value">{{ demoMetrics.sampleCount }}</strong>
          <span class="sub">Valeur d’exemple, non calculée</span>
        </article>
      </section>

      <section class="panel">
        <div class="panel-heading">
          <div>
            <h3>Univers suivi · exemples fictifs</h3>
            <p>Cours et prévisions illustratifs, indépendants des données réelles</p>
          </div>
          <span class="badge demo">DÉMO · NON RÉEL</span>
        </div>
        <div class="scroll-table">
          <table>
            <thead>
              <tr><th>Actif</th><th>Type</th><th>Clôture fictive</th><th>Séance d’exemple</th><th>Prévision fictive</th><th>Données</th><th>Source / détail</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in demoAssets" :key="row.symbol">
                <td><span class="symbol">{{ row.symbol }}</span><br><span class="muted">{{ row.name }}</span></td>
                <td class="type">{{ row.type === 'ACTION' ? 'Action' : 'ETF' }}</td>
                <td class="mono">{{ price(row.latestClose, row.currency) }}</td>
                <td>{{ prettyDate(demoSessionDate) }}</td>
                <td class="mono" :class="signedClass(row.predictedReturn)">{{ percent(row.predictedReturn) }}</td>
                <td><span class="badge demo">EXEMPLE</span></td>
                <td><span class="status-copy">Valeur fictive · aucune source de marché</span></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel">
        <div class="panel-heading">
          <div>
            <h3>Prévisions & bilan · exemples fictifs</h3>
            <p>Séance d’exemple : {{ prettyDate(demoForecastDate) }} · résultats non enregistrés</p>
          </div>
          <span class="badge demo">AUCUNE ÉVALUATION RÉELLE</span>
        </div>
        <div class="scroll-table">
          <table>
            <thead><tr><th>Actif</th><th>Score 1 · 18 h</th><th>Score 2 · 08 h</th><th>Score 3 · réalisé</th><th>Erreur matin · 3−2</th><th>Erreur soir · 3−1</th><th>Révision nuit · 2−1</th></tr></thead>
            <tbody>
              <tr v-for="item in demoForecasts" :key="item.symbol">
                <td><span class="symbol">{{ item.symbol }}</span></td>
                <td class="mono" :class="signedClass(item.score1)">{{ percent(item.score1) }}</td>
                <td class="mono" :class="signedClass(item.score2)">{{ percent(item.score2) }}</td>
                <td class="mono" :class="signedClass(item.score3)">{{ percent(item.score3) }}</td>
                <td class="mono" :class="signedClass(item.morningError)">{{ percent(item.morningError) }}</td>
                <td class="mono" :class="signedClass(item.eveningError)">{{ percent(item.eveningError) }}</td>
                <td class="mono" :class="signedClass(item.overnightRevision)">{{ percent(item.overnightRevision) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel">
        <div class="panel-heading">
          <div><h3>Évaluation · valeurs fictives</h3><p>Chiffres statiques d’illustration, sans calcul depuis des résultats réels</p></div>
          <span class="badge demo">{{ demoMetrics.sampleCount }} séances fictives</span>
        </div>
        <div class="metrics-grid">
          <div class="metric"><span>MAE d’exemple</span><strong>{{ percent(demoMetrics.mae) }}</strong><small>Valeur fictive · points de pourcentage</small></div>
          <div class="metric"><span>RMSE d’exemple</span><strong>{{ percent(demoMetrics.rmse) }}</strong><small>Valeur fictive · points de pourcentage</small></div>
          <div class="metric"><span>Direction d’exemple</span><strong>{{ demoMetrics.directionAccuracy == null ? '—' : `${formatter.format(demoMetrics.directionAccuracy)} %` }}</strong><small>Valeur fictive, non évaluée</small></div>
          <div class="metric"><span>MAE · référence fictive</span><strong>{{ percent(demoMetrics.zeroBaselineMae) }}</strong><small>Valeur fictive · points de pourcentage</small></div>
          <div class="metric"><span>RMSE · référence fictive</span><strong>{{ percent(demoMetrics.zeroBaselineRmse) }}</strong><small>Valeur fictive · points de pourcentage</small></div>
        </div>
      </section>
    </template>

    <template v-else-if="dashboard">
      <section class="summary-grid">
        <article class="summary-card">
          <span class="label">Actifs suivis</span>
          <strong class="value">{{ dashboard.assets.length }}</strong>
          <span class="sub">12 actions · 8 ETF</span>
        </article>
        <article class="summary-card">
          <span class="label">Séance cible</span>
          <strong class="value">{{ prettyDate(dashboard.nextTargetSessionDate) }}</strong>
          <span class="sub">Jours ouvrés · {{ dashboard.scheduleZone }}</span>
        </article>
        <article class="summary-card">
          <span class="label">Source réelle</span>
          <strong class="value">{{ dashboard.provider }}</strong>
          <span class="sub">Cours Marketstack · actualités Yahoo Finance</span>
        </article>
        <article class="summary-card">
          <span class="label">Scores IA évalués</span>
          <strong class="value">{{ scores.filter(row => row.aiScore?.actualScore != null).length }}</strong>
          <span class="sub">Pour la séance sélectionnée</span>
        </article>
      </section>

      <section class="panel">
        <div class="panel-heading">
          <div>
            <h3>Univers suivi</h3>
            <p>Dernière clôture OHLCV réellement reçue · cliquer un actif pour son historique</p>
          </div>
          <div class="panel-controls">Collecte automatique à 08 h, heure de Paris</div>
        </div>
        <div v-if="loading" class="loading">Chargement des données…</div>
        <div v-else class="scroll-table">
          <table>
            <thead>
              <tr><th>Actif</th><th>Type</th><th>Dernière clôture</th><th>Séance</th><th>Devise</th><th>Données</th><th>Source / détail</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in dashboard.assets" :key="row.asset.symbol" class="clickable" @click="showHistory(row.asset.symbol)">
                <td><span class="symbol">{{ row.asset.symbol }}</span><br><span class="muted">{{ row.asset.name }}</span></td>
                <td class="type">{{ row.asset.type === 'ACTION' ? 'Action' : 'ETF' }}</td>
                <td class="mono">{{ price(row.latestClose, row.asset.currency) }}</td>
                <td>{{ prettyDate(row.latestSessionDate) }}</td>
                <td>{{ row.asset.currency }}</td>
                <td><span class="badge" :class="['MANQUANT', 'ERREUR'].includes(row.status) ? 'missing' : 'ok'">{{ row.status }}</span></td>
                <td><span class="status-copy" :title="row.message">{{ row.message }}</span></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel">
        <div class="panel-heading">
          <div>
            <h3>Prévisions IA de la séance</h3>
            <p>50 = rendement nul ; chaque variation de 1 % vaut 10 points. L’écart est calculé après collecte de la clôture.</p>
          </div>
          <label class="panel-controls">Séance cible
            <input v-model="selectedDate" type="date" aria-label="Séance cible des scores">
          </label>
        </div>
        <div v-if="!scores.some(row => row.aiScore)" class="history-empty">Aucune prévision IA archivée pour cette séance.</div>
        <div v-else class="scroll-table">
          <table>
            <thead><tr><th>Actif</th><th>Score prévu</th><th>Score réel</th><th>Écart réel − prévu</th><th>Rendement réel</th><th>Analyse</th></tr></thead>
            <tbody>
              <tr v-for="row in scores" :key="row.asset.symbol">
                <td><span class="symbol">{{ row.asset.symbol }}</span><br><span class="muted">{{ row.asset.name }}</span></td>
                <td class="mono">{{ scoreOn100(row.aiScore?.predictedScore) }}</td>
                <td class="mono">{{ scoreOn100(row.aiScore?.actualScore) }}</td>
                <td class="mono" :class="signedClass(row.aiScore?.scoreError)">{{ points(row.aiScore?.scoreError) }}</td>
                <td class="mono">{{ percent(row.aiScore?.actualReturnPercent) }}</td>
                <td v-if="row.aiScore">
                  {{ row.aiScore.explanation }}<br>
                  <small class="muted">{{ row.aiScore.model }} · {{ row.aiScore.newsCount }} article(s)</small>
                </td>
                <td v-else class="muted">Pas de prévision</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <details class="panel">
        <summary>Modèles historiques (rendements en %)</summary>
        <div class="panel-heading">
          <div><h3>Scores historiques de la séance</h3><p>Modèle de clôture et ancien ajustement local des actualités.</p></div>
          <div class="actions">
            <button class="button" :disabled="busy" @click="runAction('evening')">Calculer l’ancien score du soir</button>
            <button class="button" :disabled="busy" @click="runAction('morning')">Calculer l’ancien score du matin</button>
          </div>
        </div>
        <div v-if="!scores.some(row => row.evening || row.morning || row.realized)" class="history-empty">
          Aucun snapshot réel pour cette séance. Une clôture ou un flux manquant reste vide, sans valeur de remplacement.
        </div>
        <div v-else class="scroll-table">
          <table>
            <thead><tr><th>Actif</th><th>Score 1 · 18 h</th><th>Score 2 · 08 h</th><th>Score 3 · réalisé</th><th>Erreur matin · 3−2</th><th>Erreur soir · 3−1</th><th>Révision nuit · 2−1</th><th>Actualités / ajustement</th></tr></thead>
            <tbody>
              <tr v-for="row in scores" :key="row.asset.symbol">
                <td><span class="symbol">{{ row.asset.symbol }}</span><br><span class="muted">{{ row.asset.name }}</span></td>
                <td class="mono" :class="signedClass(row.evening?.returnPercent)" :title="row.evening?.statusMessage">
                  {{ percent(row.evening?.returnPercent) }}<small v-if="row.evening" class="muted"><br>{{ row.evening.modelVersion }}</small>
                </td>
                <td class="mono" :class="signedClass(row.morning?.returnPercent)" :title="row.morning?.statusMessage">
                  {{ percent(row.morning?.returnPercent) }}<small v-if="row.morning" class="muted"><br>{{ row.morning.modelVersion }}</small>
                </td>
                <td class="mono" :class="signedClass(row.realized?.returnPercent)">{{ percent(row.realized?.returnPercent) }}</td>
                <td class="mono" :class="signedClass(row.morningError)">{{ percent(row.morningError) }}</td>
                <td class="mono" :class="signedClass(row.eveningError)">{{ percent(row.eveningError) }}</td>
                <td class="mono" :class="signedClass(row.overnightRevision)">{{ percent(row.overnightRevision) }}</td>
                <td>
                  <span class="badge" :class="['ADJUSTED', 'NO_ADJUSTMENT'].includes(row.morning?.newsStatus ?? '') ? 'ok' : 'missing'">
                    {{ row.morning?.newsStatus ?? 'PAS DE SCORE 2' }}
                  </span>
                  <small v-if="row.morning" class="status-copy" :title="row.morning.statusMessage">
                    Ajustement : {{ percent(row.morning.newsAdjustment) }} · {{ row.newsArticles.length }} article(s)
                  </small>
                  <ul v-if="row.newsArticles.length" class="news-list">
                    <li v-for="article in row.newsArticles" :key="article.id">
                      <a v-if="safeNewsUrl(article.url)" :href="safeNewsUrl(article.url) ?? undefined" target="_blank" rel="noopener noreferrer">{{ article.title }}</a>
                      <span v-else>{{ article.title }}</span>
                      <small>{{ article.publisher ?? article.source }} · {{ prettyDate(article.publishedAt) }} · sentiment {{ formatter.format(article.sentimentScore) }}</small>
                    </li>
                  </ul>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </details>

      <section v-if="metrics?.evening.observations" class="panel">
        <div class="panel-heading">
          <div><h3>Évaluation du score 1 · 18 h</h3><p>Walk-forward : score disponible avant la séance cible, comparé à la référence zéro</p></div>
          <span class="badge">{{ metrics?.evening.observations ?? 0 }} observations</span>
        </div>
        <div class="metrics-grid">
          <div class="metric"><span>MAE modèle</span><strong>{{ percent(metrics?.evening.mae) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>RMSE modèle</span><strong>{{ percent(metrics?.evening.rmse) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>Direction correcte</span><strong>{{ metrics?.evening.directionAccuracy == null ? '—' : `${formatter.format(metrics.evening.directionAccuracy)} %` }}</strong><small>prédictions non neutres</small></div>
          <div class="metric"><span>MAE · référence zéro</span><strong>{{ percent(metrics?.evening.zeroBaselineMae) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>RMSE · référence zéro</span><strong>{{ percent(metrics?.evening.zeroBaselineRmse) }}</strong><small>points de pourcentage</small></div>
        </div>
      </section>

      <section v-if="metrics?.morning.observations" class="panel">
        <div class="panel-heading">
          <div><h3>Évaluation du score 2 · 08 h</h3><p>Walk-forward : scores ajustés au sentiment local, comparés à la référence zéro</p></div>
          <span class="badge">{{ metrics?.morning.observations ?? 0 }} observations</span>
        </div>
        <div class="metrics-grid">
          <div class="metric"><span>MAE modèle</span><strong>{{ percent(metrics?.morning.mae) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>RMSE modèle</span><strong>{{ percent(metrics?.morning.rmse) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>Direction correcte</span><strong>{{ metrics?.morning.directionAccuracy == null ? '—' : `${formatter.format(metrics.morning.directionAccuracy)} %` }}</strong><small>prédictions non neutres</small></div>
          <div class="metric"><span>MAE · référence zéro</span><strong>{{ percent(metrics?.morning.zeroBaselineMae) }}</strong><small>points de pourcentage</small></div>
          <div class="metric"><span>RMSE · référence zéro</span><strong>{{ percent(metrics?.morning.zeroBaselineRmse) }}</strong><small>points de pourcentage</small></div>
        </div>
      </section>

      <section v-if="selectedSymbol" class="panel">
        <div class="panel-heading">
          <div><h3>Historique · {{ selectedSymbol }}</h3><p>Cours récupérés et prévisions évaluées</p></div>
          <button class="button" @click="selectedSymbol = ''; history = null">Fermer</button>
        </div>
        <div v-if="!history" class="loading">Chargement de l’historique…</div>
        <template v-else>
          <div v-if="history.metrics.evening.observations || history.metrics.morning.observations" class="metrics-grid">
            <div class="metric"><span>Score 1 évalué</span><strong>{{ history.metrics.evening.observations }}</strong></div>
            <div class="metric"><span>MAE score 1</span><strong>{{ percent(history.metrics.evening.mae) }}</strong></div>
            <div class="metric"><span>Score 2 évalué</span><strong>{{ history.metrics.morning.observations }}</strong></div>
            <div class="metric"><span>MAE score 2</span><strong>{{ percent(history.metrics.morning.mae) }}</strong></div>
          </div>
          <div class="scroll-table">
            <table>
              <thead><tr><th>Séance</th><th>Clôture</th><th>Source</th></tr></thead>
              <tbody><tr v-for="bar in history.bars.slice(-10).reverse()" :key="bar.sessionDate"><td>{{ prettyDate(bar.sessionDate) }}</td><td class="mono">{{ price(bar.close, currencyForSymbol(history.symbol)) }}</td><td>{{ bar.source }}</td></tr></tbody>
            </table>
          </div>
          <div class="panel-heading">
            <div><h3>Prévisions et résultats archivés</h3></div>
          </div>
          <div v-if="!history.scores.length" class="history-empty">Aucun snapshot archivé pour cet actif.</div>
          <div v-else class="scroll-table">
            <table>
              <thead><tr><th>Cible</th><th>Prévision IA</th><th>Score réel</th><th>Écart</th><th>Rendement réel</th><th>Ancien score soir</th><th>Ancien score matin</th><th>Ancien score réalisé</th></tr></thead>
              <tbody>
                <tr v-for="item in history.scores.slice().reverse()" :key="item.targetSessionDate">
                  <td>{{ prettyDate(item.targetSessionDate) }}</td>
                  <td class="mono" :title="item.aiScore?.explanation">{{ scoreOn100(item.aiScore?.predictedScore) }}</td>
                  <td class="mono">{{ scoreOn100(item.aiScore?.actualScore) }}</td>
                  <td class="mono">{{ points(item.aiScore?.scoreError) }}</td>
                  <td class="mono">{{ percent(item.aiScore?.actualReturnPercent) }}</td>
                  <td class="mono">{{ percent(item.evening?.returnPercent) }}</td>
                  <td class="mono">{{ percent(item.morning?.returnPercent) }}</td>
                  <td class="mono">{{ percent(item.realized?.returnPercent) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
      </section>
    </template>
    <div v-else-if="loading" class="loading">Connexion au backend…</div>

    <p class="disclaimer">Boubourse est un outil d’expérimentation et d’analyse statistique. Il ne constitue pas un conseil financier, ne recommande aucune transaction et ne transmet aucun ordre de bourse.</p>
  </main>
</template>
