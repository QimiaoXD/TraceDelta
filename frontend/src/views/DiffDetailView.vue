<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteDiffApi,
  getDiffDetailApi,
  listDiffCasesApi,
  type DiagnosticClue,
  type DiffAlignmentStatus,
  type DiffCaseItem,
  type DiffReportDetail,
  type RegressionDimension,
} from '../api/diff'
import {
  evaluateGateApi,
  listGateResultsApi,
  type GateResultView,
} from '../api/gate'
import { getTraceByIdApi, type TraceDetail } from '../api/trace'
import { useConsoleDataStore } from '../stores/consoleData'
import TdIcon from '../components/TdIcon.vue'
import { formatDateTime } from '../utils/format'
import {
  dimensionLabel,
  formatCostUsd,
  formatLatency,
  formatPercent,
  formatPercentDelta,
  formatQualityScore,
  formatRatio,
  formatScoreDelta,
  gateStatusMeta,
  scoreConclusionMeta,
  statusTagClass,
} from '../utils/runFormat'
import { extractTraceTimingBreakdown } from '../utils/traceTiming'

const VALID_DIMENSIONS: RegressionDimension[] = [
  'FUNCTIONAL',
  'QUALITY',
  'PERFORMANCE',
  'COST',
  'RELIABILITY',
]
const VALID_ALIGNMENTS: Array<'ALL' | DiffAlignmentStatus> = [
  'ALIGNED',
  'BASE_ONLY',
  'CANDIDATE_ONLY',
  'ALL',
]
const VALID_FAIR: Array<'ALL' | 'FAIR' | 'UNFAIR'> = ['ALL', 'FAIR', 'UNFAIR']

const route = useRoute()
const router = useRouter()
const store = useConsoleDataStore()

const diffId = computed(() => Number(route.params.id))

const report = ref<DiffReportDetail | null>(null)
const cases = ref<DiffCaseItem[]>([])
const gateResults = ref<GateResultView[]>([])
const selectedGateRuleId = ref<number | null>(null)
const gating = ref(false)
const diffGateRules = computed(() => store.gateRules.filter((r) => r.scope === 'DIFF'))
const loading = ref(false)
const loadError = ref('')

const activeDimension = ref<'ALL' | RegressionDimension>('ALL')
const onlyRegressed = ref(false)
const alignmentFilter = ref<'ALL' | DiffAlignmentStatus>('ALIGNED')
const fairFilter = ref<'ALL' | 'FAIR' | 'UNFAIR'>('ALL')
const keyword = ref('')

const drawerVisible = ref(false)
const selectedCase = ref<DiffCaseItem | null>(null)
const hydrated = ref(false)

// Per-case Trace timing cache for the diagnostic drawer
const traceCache = new Map<string, TraceDetail>()
const baseTraceDetail = ref<TraceDetail | null>(null)
const candidateTraceDetail = ref<TraceDetail | null>(null)
const traceLoading = ref(false)
const traceLoadNote = ref('')

const filteredCases = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return cases.value.filter((c) => {
    if (alignmentFilter.value !== 'ALL' && c.alignmentStatus !== alignmentFilter.value) {
      return false
    }
    if (onlyRegressed.value && !c.anyRegressed) {
      return false
    }
    if (fairFilter.value === 'FAIR' && !c.fairComparison) {
      return false
    }
    if (fairFilter.value === 'UNFAIR' && c.fairComparison) {
      return false
    }
    if (activeDimension.value !== 'ALL') {
      if (!c.regressedDimensions.includes(activeDimension.value)) {
        return false
      }
    }
    if (!q) return true
    const clueText = (c.diagnostics?.clues ?? []).map((x) => x.summary).join(' ').toLowerCase()
    return c.caseKey.toLowerCase().includes(q) || clueText.includes(q)
  })
})

const effectivePairedCoverage = computed(() => {
  const r = report.value
  if (!r) return null
  if (r.pairedCoverageRatio !== null && r.pairedCoverageRatio !== undefined) {
    return r.pairedCoverageRatio
  }
  const unionTotal = r.alignedCases + r.baseOnlyCases + r.candidateOnlyCases
  return unionTotal > 0 ? r.alignedCases / unionTotal : 0
})

const totalRegressedCaseCount = computed(() =>
  cases.value.filter((c) => c.alignmentStatus === 'ALIGNED' && c.anyRegressed).length,
)

const dimensionCards = computed(() => {
  if (!report.value) return []
  const r = report.value
  return [
    {
      key: 'FUNCTIONAL' as RegressionDimension,
      title: '功能退化',
      desc: '通过 → 不通过',
      count: r.functionalRegressions,
      extra: r.functionalImprovements > 0 ? `改善 +${r.functionalImprovements}` : '',
    },
    {
      key: 'QUALITY' as RegressionDimension,
      title: '质量退化',
      desc: `单题降幅 ≥ ${r.thresholds.qualityDropThreshold}`,
      count: r.qualityRegressions,
      extra: r.qualityImprovements > 0 ? `提升 +${r.qualityImprovements}` : '',
    },
    {
      key: 'PERFORMANCE' as RegressionDimension,
      title: '性能退化',
      desc: `目标延迟 ≥ ${r.thresholds.latencyRatioThreshold}x 且 +${r.thresholds.latencyMinDeltaMs}ms`,
      count: r.performanceRegressions,
      extra: '',
    },
    {
      key: 'COST' as RegressionDimension,
      title: '成本退化',
      desc: `Token/费用 ≥ ${r.thresholds.tokenRatioThreshold}x`,
      count: r.costRegressions,
      extra: '',
    },
    {
      key: 'RELIABILITY' as RegressionDimension,
      title: '可靠性退化',
      desc: '执行成功 → 失败/跳过',
      count: r.reliabilityRegressions,
      extra: r.reliabilityImprovements > 0 ? `恢复 +${r.reliabilityImprovements}` : '',
    },
  ]
})

const topRegressions = computed(() =>
  dimensionCards.value
    .filter((d) => d.count > 0)
    .sort((a, b) => b.count - a.count),
)

const latestGateResult = computed(() => (gateResults.value.length > 0 ? gateResults.value[0] : null))

const baseTiming = computed(() =>
  extractTraceTimingBreakdown(baseTraceDetail.value, selectedCase.value?.baseLatencyMs),
)

const candidateTiming = computed(() =>
  extractTraceTimingBreakdown(candidateTraceDetail.value, selectedCase.value?.candidateLatencyMs),
)

function formatMsDelta(baseMs: number | null, candMs: number | null): string {
  if (baseMs === null || candMs === null) return '—'
  const delta = candMs - baseMs
  if (delta === 0) return '0 ms'
  return `${delta > 0 ? '+' : ''}${delta} ms`
}

function deltaToneClass(baseMs: number | null, candMs: number | null): string {
  if (baseMs === null || candMs === null) return ''
  if (candMs > baseMs) return 'delta-neg'
  if (candMs < baseMs) return 'delta-pos'
  return ''
}

function buildQueryFromState(overrideCaseKey?: string | null): LocationQueryRaw {
  const q: LocationQueryRaw = {}
  if (activeDimension.value !== 'ALL') q.dim = activeDimension.value
  if (onlyRegressed.value) q.regressed = '1'
  if (alignmentFilter.value !== 'ALIGNED') q.align = alignmentFilter.value
  if (fairFilter.value !== 'ALL') q.fair = fairFilter.value
  if (keyword.value.trim()) q.q = keyword.value.trim()
  const caseKey =
    overrideCaseKey !== undefined
      ? overrideCaseKey
      : drawerVisible.value && selectedCase.value
        ? selectedCase.value.caseKey
        : null
  if (caseKey) q.case = caseKey
  return q
}

function serializeQuery(q: Record<string, unknown>): string {
  const keys = Object.keys(q)
    .filter((k) => q[k] !== undefined && q[k] !== null && q[k] !== '')
    .sort()
  return keys.map((k) => `${k}=${String(q[k])}`).join('&')
}

function syncQueryState() {
  if (!hydrated.value) return
  const nextQuery = buildQueryFromState()
  if (serializeQuery(nextQuery as Record<string, unknown>) === serializeQuery(route.query as Record<string, unknown>)) {
    return
  }
  router.replace({ query: nextQuery })
}

function hydrateFromRouteQuery() {
  const q = route.query
  const dim = typeof q.dim === 'string' && VALID_DIMENSIONS.includes(q.dim as RegressionDimension)
    ? (q.dim as RegressionDimension)
    : 'ALL'
  const reg = q.regressed === '1' || q.regressed === 'true'
  const align = typeof q.align === 'string' && VALID_ALIGNMENTS.includes(q.align as 'ALL' | DiffAlignmentStatus)
    ? (q.align as 'ALL' | DiffAlignmentStatus)
    : 'ALIGNED'
  const fair = typeof q.fair === 'string' && VALID_FAIR.includes(q.fair as 'ALL' | 'FAIR' | 'UNFAIR')
    ? (q.fair as 'ALL' | 'FAIR' | 'UNFAIR')
    : 'ALL'
  const kw = typeof q.q === 'string' ? q.q : ''

  activeDimension.value = dim
  onlyRegressed.value = reg
  alignmentFilter.value = align
  fairFilter.value = fair
  keyword.value = kw

  const targetCaseKey = typeof q.case === 'string' ? q.case : ''
  if (targetCaseKey) {
    const matched = cases.value.find((c) => c.caseKey === targetCaseKey) ?? null
    if (matched) {
      selectedCase.value = matched
      drawerVisible.value = true
      void loadCaseTraces(matched)
    } else {
      selectedCase.value = null
      drawerVisible.value = false
    }
  } else {
    drawerVisible.value = false
  }
}

function buildTraceLink(traceId: string, side: 'base' | 'candidate', focusKind?: string | null) {
  const returnQuery = buildQueryFromState(selectedCase.value?.caseKey ?? null)
  const resolved = router.resolve({
    path: `/diffs/${diffId.value}`,
    query: returnQuery,
  })
  const query: LocationQueryRaw = {
    returnTo: resolved.fullPath,
    fromDiff: String(diffId.value),
    side,
  }
  if (selectedCase.value?.caseKey) {
    query.fromCase = selectedCase.value.caseKey
  }
  if (focusKind) {
    query.focusKind = focusKind
  }
  return {
    path: `/traces/${traceId}`,
    query,
  }
}

function clueRelationNote(clue: DiagnosticClue, item: DiffCaseItem): string | null {
  if (clue.spanKind === 'EVALUATOR') {
    if (clue.code === 'SPAN_LATENCY_DELTA') {
      const baseNote =
        '口径关系：该耗时变化位于评分阶段（EVALUATOR），会计入「端到端总耗时」，但不计入性能退化（PERFORMANCE）判定口径（性能退化仅按目标调用耗时 LLM_CALL / HTTP_CALL 判定）。'
      if (item.performanceRegressed) {
        return `${baseNote}本用例同时触发了性能退化，说明目标调用耗时本身也达到退化阈值，建议结合上方目标调用耗时与候选 Trace 核查。`
      }
      return `${baseNote}本用例未触发性能退化，属于评分侧耗时波动。`
    }
    if (clue.code === 'FIRST_FAILED_ASSERTION') {
      return '口径关系：该线索指向评分阶段（EVALUATOR）的断言失败，是功能退化（FUNCTIONAL）判定依据，与性能退化耗时指标相互独立。'
    }
    return '口径关系：该线索归属评分阶段（EVALUATOR），仅影响评分结论与端到端总耗时，不直接触发目标性能退化判定。'
  }
  if (
    (clue.spanKind === 'LLM_CALL' || clue.spanKind === 'HTTP_CALL') &&
    clue.code === 'SPAN_LATENCY_DELTA'
  ) {
    return '口径关系：该线索直接对应目标调用耗时，与触发性能退化（PERFORMANCE）判定的指标同源。'
  }
  return null
}

async function fetchTraceCached(traceId: string | null): Promise<TraceDetail | null> {
  if (!traceId) return null
  const hit = traceCache.get(traceId)
  if (hit) return hit
  const detail = await getTraceByIdApi(traceId)
  traceCache.set(traceId, detail)
  return detail
}

async function loadCaseTraces(item: DiffCaseItem) {
  baseTraceDetail.value = null
  candidateTraceDetail.value = null
  traceLoadNote.value = ''
  if (!item.baseTraceId && !item.candidateTraceId) return

  traceLoading.value = true
  try {
    const [bRes, cRes] = await Promise.allSettled([
      fetchTraceCached(item.baseTraceId),
      fetchTraceCached(item.candidateTraceId),
    ])
    // Guard against stale response if user switched cases quickly
    if (selectedCase.value?.id !== item.id) return
    if (bRes.status === 'fulfilled') baseTraceDetail.value = bRes.value
    if (cRes.status === 'fulfilled') candidateTraceDetail.value = cRes.value
    if (bRes.status === 'rejected' || cRes.status === 'rejected') {
      traceLoadNote.value = '部分 Trace 详情暂不可用，评分耗时与端到端耗时可能缺失，目标调用耗时不受影响。'
    }
  } finally {
    if (selectedCase.value?.id === item.id) {
      traceLoading.value = false
    }
  }
}

function toggleDimension(dim: RegressionDimension) {
  if (activeDimension.value === dim) {
    activeDimension.value = 'ALL'
  } else {
    activeDimension.value = dim
    alignmentFilter.value = 'ALIGNED'
  }
}

function focusDimensionFromHero(dim: RegressionDimension) {
  activeDimension.value = dim
  alignmentFilter.value = 'ALIGNED'
  const el = document.getElementById('diff-cases-section')
  el?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

function openCaseDrawer(item: DiffCaseItem) {
  selectedCase.value = item
  drawerVisible.value = true
  void loadCaseTraces(item)
}

function resetFilters() {
  activeDimension.value = 'ALL'
  onlyRegressed.value = false
  fairFilter.value = 'ALL'
  keyword.value = ''
}

function severityTone(severity: string): 'danger' | 'warning' | 'neutral' {
  if (severity === 'HIGH') return 'danger'
  if (severity === 'MEDIUM') return 'warning'
  return 'neutral'
}

async function fetchAll() {
  hydrated.value = false
  loading.value = true
  loadError.value = ''
  try {
    const [detail, caseList, gateList] = await Promise.all([
      getDiffDetailApi(diffId.value),
      listDiffCasesApi(diffId.value),
      listGateResultsApi({ scope: 'DIFF', targetId: diffId.value }),
    ])
    report.value = detail
    cases.value = caseList
    gateResults.value = gateList
    if (!store.gateRulesLoaded) {
      await store.fetchGateRules().catch(() => undefined)
    }
    if (!selectedGateRuleId.value && diffGateRules.value.length > 0) {
      selectedGateRuleId.value = diffGateRules.value[0].id
    }
    store.rememberDiffName(detail.id, detail.name)
    hydrateFromRouteQuery()
    hydrated.value = true
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载回归对比报告失败'
  } finally {
    loading.value = false
  }
}

async function handleDiffGate() {
  if (!report.value || !selectedGateRuleId.value || gating.value) return
  gating.value = true
  try {
    const res = await evaluateGateApi({
      ruleId: selectedGateRuleId.value,
      scope: 'DIFF',
      targetId: report.value.id,
    })
    gateResults.value = [res, ...gateResults.value]
    ElMessage[res.status === 'PASSED' ? 'success' : 'warning'](
      `Diff 质量门禁判定完成：${gateStatusMeta(res.status).label}`,
    )
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '执行质量门禁失败')
  } finally {
    gating.value = false
  }
}

async function handleDelete() {
  if (!report.value) return
  try {
    await ElMessageBox.confirm(`确认删除回归对比报告「${report.value.name}」？`, '删除报告', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  const id = report.value.id
  await deleteDiffApi(id)
  store.removeDiffCache(id)
  ElMessage.success('回归对比报告已删除')
  router.push('/diffs')
}

watch(
  [activeDimension, onlyRegressed, alignmentFilter, fairFilter, keyword, drawerVisible, selectedCase],
  syncQueryState,
)
watch(diffId, fetchAll)
onMounted(fetchAll)
</script>

<template>
  <div class="view-stack">
    <div v-if="loadError" class="error-banner" role="alert">
      <span class="error-banner-body">
        <TdIcon name="alert-circle" :size="15" />
        <span>{{ loadError }}</span>
      </span>
      <button type="button" class="btn btn--secondary btn--sm" @click="fetchAll">
        <TdIcon name="refresh" :size="13" />
        <span>重试</span>
      </button>
    </div>

    <template v-else-if="report">
      <header class="view-header">
        <div class="view-title-group">
          <h1 class="view-title">{{ report.name }}</h1>
          <span class="micro-badge mono">{{ formatDateTime(report.createdAt) }}</span>
        </div>
        <div class="view-actions">
          <router-link :to="`/runs/${report.baseRunId}`" class="btn btn--secondary btn--sm">
            <span>基准看板 #{{ report.baseRunId }}</span>
          </router-link>
          <router-link :to="`/runs/${report.candidateRunId}`" class="btn btn--secondary btn--sm">
            <span>候选看板 #{{ report.candidateRunId }}</span>
          </router-link>
          <button type="button" class="btn btn--secondary btn--sm" @click="handleDelete">
            <TdIcon name="trash" :size="13" />
            <span>删除报告</span>
          </button>
        </div>
      </header>

      <!-- Frozen Run Snapshots Header -->
      <section class="panel-card compare-meta-bar mono">
        <div class="compare-side">
          <span class="micro-badge">基准 Base #{{ report.baseRunId }}</span>
          <strong>{{ report.baseRunNameSnapshot }}</strong>
          <span class="cell-muted">{{ report.baseDatasetSnapshot }} · {{ report.baseModelSnapshot }}</span>
        </div>
        <span class="compare-arrow" aria-hidden="true">→</span>
        <div class="compare-side">
          <span class="micro-badge">候选 Candidate #{{ report.candidateRunId }}</span>
          <strong>{{ report.candidateRunNameSnapshot }}</strong>
          <span class="cell-muted">{{ report.candidateDatasetSnapshot }} · {{ report.candidateModelSnapshot }}</span>
        </div>
      </section>

      <!-- Above-the-Fold Decision Strip: Comparability / Primary Regressions / Quality Gate -->
      <section class="decision-strip" aria-label="回归报告首屏决策摘要">
        <!-- 1. Comparable Sample Summary -->
        <article class="decision-card">
          <div class="decision-card-head">
            <span class="decision-k">可比样本与公平性</span>
            <span
              :class="statusTagClass(
                report.scoringConfigCompatible === false || (effectivePairedCoverage ?? 1) < 1 || report.unfairCases > 0
                  ? 'warning'
                  : 'success',
              )"
            >
              <TdIcon
                :name="
                  report.scoringConfigCompatible === false || (effectivePairedCoverage ?? 1) < 1 || report.unfairCases > 0
                    ? 'alert-triangle'
                    : 'check-circle'
                "
                :size="11"
              />
              <span>
                {{
                  report.scoringConfigCompatible === false
                    ? '评分不兼容'
                    : (effectivePairedCoverage ?? 1) < 1
                      ? '样本非全覆盖'
                      : report.unfairCases > 0
                        ? '含哈希变更'
                        : '严格可比'
                }}
              </span>
            </span>
          </div>
          <div class="decision-main mono">
            <strong>{{ report.fairAlignedCases }}</strong>
            <span class="decision-main-sub">/ {{ report.alignedCases }} 条同 Key 同 Hash</span>
          </div>
          <div class="decision-foot mono">
            <span>覆盖率 {{ formatPercent(effectivePairedCoverage) }}</span>
            <span>·</span>
            <span>哈希变更 {{ report.unfairCases }}</span>
            <span>·</span>
            <span>单边 {{ report.baseOnlyCases }}/{{ report.candidateOnlyCases }}</span>
          </div>
        </article>

        <!-- 2. Primary Regressions Summary -->
        <article class="decision-card">
          <div class="decision-card-head">
            <span class="decision-k">主要退化概览</span>
            <span class="micro-badge mono">
              退化用例 {{ totalRegressedCaseCount }} / {{ report.alignedCases }}
            </span>
          </div>
          <div v-if="topRegressions.length > 0" class="decision-reg-list">
            <button
              v-for="item in topRegressions.slice(0, 3)"
              :key="item.key"
              type="button"
              class="decision-reg-pill"
              :class="{ 'is-active': activeDimension === item.key }"
              @click="focusDimensionFromHero(item.key)"
            >
              <span>{{ item.title }}</span>
              <strong class="mono">{{ item.count }}</strong>
            </button>
          </div>
          <div v-else class="decision-zero-state">
            <span :class="statusTagClass('success')">
              <TdIcon name="check-circle" :size="12" />
              <span>五维零退化</span>
            </span>
          </div>
          <div class="decision-foot">
            点击退化维度可直接定位到下方逐题诊断列表
          </div>
        </article>

        <!-- 3. Inline DIFF Quality Gate Summary & Action -->
        <article class="decision-card">
          <div class="decision-card-head">
            <span class="decision-k">Diff 质量门禁判定</span>
            <span
              v-if="latestGateResult"
              :class="statusTagClass(gateStatusMeta(latestGateResult.status).tone)"
            >
              <TdIcon :name="gateStatusMeta(latestGateResult.status).icon" :size="11" />
              <span>{{ gateStatusMeta(latestGateResult.status).label }}</span>
            </span>
            <span v-else class="micro-badge">尚未执行判定</span>
          </div>

          <div class="gate-inline-controls">
            <el-select
              v-if="diffGateRules.length > 0"
              v-model="selectedGateRuleId"
              size="small"
              placeholder="选择 DIFF 门禁规则"
              class="gate-rule-select"
            >
              <el-option v-for="r in diffGateRules" :key="r.id" :label="r.name" :value="r.id" />
            </el-select>
            <button
              v-if="diffGateRules.length > 0"
              type="button"
              class="btn btn--secondary btn--sm"
              :disabled="!selectedGateRuleId || gating"
              @click="handleDiffGate"
            >
              <TdIcon name="shield-check" :size="13" />
              <span>{{ gating ? '判定中…' : '执行门禁' }}</span>
            </button>
            <router-link v-else to="/gates" class="btn btn--secondary btn--sm">前往配置规则</router-link>
          </div>

          <div v-if="latestGateResult" class="decision-foot mono">
            规则：{{ latestGateResult.gateRuleNameSnapshot }} ·
            通过 {{ latestGateResult.triggers.filter((t) => t.passed).length }}/{{ latestGateResult.triggers.length }} 项
          </div>
          <div v-else class="decision-foot">
            遵循 Fail-Closed：先验可比性与评分口径，再核验五维阈值
          </div>
        </article>
      </section>

      <!-- Gate Triggers Detail Strip (only when gate has been executed) -->
      <section v-if="latestGateResult && latestGateResult.triggers.length > 0" class="panel-card gate-triggers-panel">
        <div class="gate-triggers-head">
          <strong class="section-sub-title">最新门禁逐项核验明细</strong>
          <span class="cell-muted mono">{{ formatDateTime(latestGateResult.evaluatedAt) }}</span>
        </div>
        <div class="gate-trigger-list">
          <div v-for="(t, idx) in latestGateResult.triggers" :key="idx" class="gate-trigger-row">
            <span class="gate-trigger-msg">{{ t.message }}</span>
            <span :class="statusTagClass(t.passed ? 'success' : 'danger')">
              {{ t.passed ? '通过' : '拦截' }}
            </span>
          </div>
        </div>
      </section>

      <!-- Honest Fairness, Comparability & Scoring Compatibility Disclosures -->
      <div
        v-if="report.pairedCoverageRatio !== null && report.pairedCoverageRatio !== undefined && report.pairedCoverageRatio < 1"
        class="notice-banner notice-banner--warning"
        role="status"
      >
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>
            严格可比性提示：配对覆盖率为 {{ formatPercent(report.pairedCoverageRatio) }}
            （共同 {{ report.alignedCases }} 条 / 同 Key 同 Hash 可比 {{ report.fairAlignedCases }} 条 / 哈希变更 {{ report.unfairCases }} 条 / 基准独有 {{ report.baseOnlyCases }} 条 / 候选独有 {{ report.candidateOnlyCases }} 条）
          </strong>
          <p>严格 Diff 门禁默认要求 100% 配对覆盖率且退化计数与通过率差仅按可比交集计算，防止删减失败用例或零交集误放行。</p>
        </div>
      </div>

      <div
        v-if="report.scoringConfigCompatible === false"
        class="notice-banner notice-banner--warning"
        role="status"
      >
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>评分配置不兼容：{{ report.scoringCompatibilityReason || '基准与候选使用了不同的评分配置' }}</strong>
          <p>涉及功能或质量维度的严格 Diff 门禁将自动拦截，请确保两边评分口径一致或通过 L2 离线重评对齐后再对比。</p>
        </div>
      </div>

      <div v-if="report.unfairCases > 0" class="notice-banner notice-banner--warning" role="status">
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>公平性校验提示：检测到 {{ report.unfairCases }} 条对齐用例的 case_hash 已变更（非严格公平对比）</strong>
          <p>
            共对齐 <span class="mono">{{ report.alignedCases }}</span> 条用例（其中严格公平
            <span class="mono">{{ report.fairAlignedCases }}</span> 条，哈希变更
            <span class="mono">{{ report.unfairCases }}</span> 条）。内容变更用例已标注「非公平」，其差异结论仅供辅助参考。
          </p>
        </div>
      </div>

      <div
        v-if="report.baseOnlyCases > 0 || report.candidateOnlyCases > 0"
        class="notice-banner"
        role="status"
      >
        <TdIcon name="info" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>数据集用例集合存在差异</strong>
          <p>
            仅基准存在 <span class="mono">{{ report.baseOnlyCases }}</span> 条、仅候选存在
            <span class="mono">{{ report.candidateOnlyCases }}</span> 条；单边用例不计入五维退化统计，可在下方切换对齐状态单独查看。
          </p>
        </div>
      </div>

      <div
        v-if="report.baseTraceIncomplete || report.candidateTraceIncomplete"
        class="notice-banner notice-banner--warning"
        role="status"
      >
        <TdIcon name="layers" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>部分 Trace Span 因异步写入背压丢弃，步骤级耗时诊断可能不完整</strong>
          <p>核心评分与五维回归统计不受影响，仅部分用例的 Span 耗时诊断线索可能缺失。</p>
        </div>
      </div>

      <!-- Run-level Overall Metric Deltas -->
      <section class="panel-card">
        <div class="metrics-grid">
          <div class="metric-item">
            <span class="metric-label">整体通过率（AND）</span>
            <strong class="metric-value mono">
              {{ formatPercent(report.basePassRate) }} → {{ formatPercent(report.candidatePassRate) }}
            </strong>
            <span
              class="metric-delta mono"
              :class="(report.passRateDelta ?? 0) < 0 ? 'delta-neg' : (report.passRateDelta ?? 0) > 0 ? 'delta-pos' : ''"
            >
              {{ formatPercentDelta(report.passRateDelta) }}
            </span>
          </div>

          <div class="metric-item">
            <span class="metric-label">平均质量分</span>
            <strong class="metric-value mono">
              {{ formatQualityScore(report.baseAvgQualityScore) }} → {{ formatQualityScore(report.candidateAvgQualityScore) }}
            </strong>
            <span
              class="metric-delta mono"
              :class="(report.avgQualityScoreDelta ?? 0) < 0 ? 'delta-neg' : (report.avgQualityScoreDelta ?? 0) > 0 ? 'delta-pos' : ''"
            >
              {{ formatScoreDelta(report.avgQualityScoreDelta) }}
            </span>
          </div>

          <div class="metric-item">
            <span class="metric-label">目标调用 P95 / 平均延迟</span>
            <strong class="metric-value mono">
              {{ formatLatency(report.baseP95LatencyMs) }} → {{ formatLatency(report.candidateP95LatencyMs) }}
            </strong>
            <span class="metric-delta mono">
              均 {{ formatLatency(report.baseAvgLatencyMs) }} → {{ formatLatency(report.candidateAvgLatencyMs) }}
            </span>
          </div>

          <div class="metric-item">
            <span class="metric-label">总 Tokens / 累计费用</span>
            <strong class="metric-value mono">
              {{ report.baseTotalTokens.toLocaleString() }} → {{ report.candidateTotalTokens.toLocaleString() }}
            </strong>
            <span class="metric-delta mono">
              {{ formatCostUsd(report.baseTotalCostUsd) }} → {{ formatCostUsd(report.candidateTotalCostUsd) }}
            </span>
          </div>

          <div class="metric-item">
            <span class="metric-label">执行失败率</span>
            <strong class="metric-value mono">
              {{ formatPercent(report.baseExecFailureRate) }} → {{ formatPercent(report.candidateExecFailureRate) }}
            </strong>
            <span class="metric-delta mono">仅统计 EXEC_FAILED / SKIPPED</span>
          </div>
        </div>
      </section>

      <!-- 5 Clickable Regression Dimension Cards -->
      <section class="dim-cards-grid" aria-label="五维回归汇总（点击筛选）">
        <button
          v-for="card in dimensionCards"
          :key="card.key"
          type="button"
          class="dim-card"
          :class="{
            'is-active': activeDimension === card.key,
            'has-regression': card.count > 0,
          }"
          :aria-pressed="activeDimension === card.key"
          @click="toggleDimension(card.key)"
        >
          <div class="dim-card-head">
            <span class="dim-card-title">{{ card.title }}</span>
            <span v-if="card.extra" class="dim-card-extra mono">{{ card.extra }}</span>
          </div>
          <div class="dim-card-count mono">{{ card.count }}</div>
          <div class="dim-card-desc mono">{{ card.desc }}</div>
        </button>
      </section>

      <!-- Per-Evaluator Pass Rate Delta Table -->
      <section v-if="report.evaluatorDeltas.length > 0" class="panel-card">
        <div class="section-head">
          <h2 class="section-sub-title">分断言类型通过率对比（定位格式错 vs 内容错）</h2>
        </div>
        <div class="data-table-wrap table-embedded">
          <table class="data-table eval-delta-table">
            <thead>
              <tr>
                <th>评分器类型</th>
                <th class="col-num">基准通过率</th>
                <th class="col-num">候选通过率</th>
                <th class="col-num">变化量</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="ed in report.evaluatorDeltas" :key="ed.evaluatorType">
                <td class="mono"><span class="micro-badge">{{ ed.evaluatorType }}</span></td>
                <td class="col-num mono">
                  {{ formatPercent(ed.basePassRate) }}
                  <span class="cell-sub">({{ ed.basePassed }}/{{ ed.baseTotal }})</span>
                </td>
                <td class="col-num mono">
                  {{ formatPercent(ed.candidatePassRate) }}
                  <span class="cell-sub">({{ ed.candidatePassed }}/{{ ed.candidateTotal }})</span>
                </td>
                <td class="col-num mono">
                  <span
                    :class="(ed.passRateDelta ?? 0) < 0 ? 'delta-neg' : (ed.passRateDelta ?? 0) > 0 ? 'delta-pos' : 'cell-muted'"
                  >
                    {{ formatPercentDelta(ed.passRateDelta) }}
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- Case-Level Diff Filters & Table -->
      <div id="diff-cases-section" class="view-toolbar">
        <div class="view-toolbar-group">
          <div class="seg-control seg-control--sm" role="group" aria-label="按对齐状态筛选">
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': alignmentFilter === 'ALIGNED' }"
              @click="alignmentFilter = 'ALIGNED'"
            >
              对齐 ({{ report.alignedCases }})
            </button>
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': alignmentFilter === 'BASE_ONLY' }"
              @click="alignmentFilter = 'BASE_ONLY'"
            >
              仅基准 ({{ report.baseOnlyCases }})
            </button>
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': alignmentFilter === 'CANDIDATE_ONLY' }"
              @click="alignmentFilter = 'CANDIDATE_ONLY'"
            >
              仅候选 ({{ report.candidateOnlyCases }})
            </button>
            <button
              type="button"
              class="seg-btn"
              :class="{ 'is-active': alignmentFilter === 'ALL' }"
              @click="alignmentFilter = 'ALL'"
            >
              全部
            </button>
          </div>

          <button
            type="button"
            class="btn btn--sm"
            :class="onlyRegressed ? 'btn--primary' : 'btn--secondary'"
            :aria-pressed="onlyRegressed"
            @click="onlyRegressed = !onlyRegressed"
          >
            <span>仅看退化用例</span>
          </button>

          <div v-if="report.unfairCases > 0" class="seg-control seg-control--sm" role="group" aria-label="按公平性筛选">
            <button type="button" class="seg-btn" :class="{ 'is-active': fairFilter === 'ALL' }" @click="fairFilter = 'ALL'">
              全部公平性
            </button>
            <button type="button" class="seg-btn" :class="{ 'is-active': fairFilter === 'FAIR' }" @click="fairFilter = 'FAIR'">
              仅公平
            </button>
            <button type="button" class="seg-btn" :class="{ 'is-active': fairFilter === 'UNFAIR' }" @click="fairFilter = 'UNFAIR'">
              仅非公平
            </button>
          </div>

          <div class="search-box">
            <TdIcon name="search" :size="14" class="search-box-icon" />
            <input
              v-model="keyword"
              type="search"
              class="search-box-input"
              placeholder="按 case_key 或诊断线索搜索…"
              aria-label="搜索对比用例"
            />
          </div>
        </div>

        <span class="view-count mono">
          {{ filteredCases.length }} / {{ cases.length }} 条
          <button
            v-if="activeDimension !== 'ALL' || onlyRegressed || fairFilter !== 'ALL' || keyword.trim()"
            type="button"
            class="btn btn--ghost btn--sm reset-filter-btn"
            @click="resetFilters"
          >
            重置筛选
          </button>
        </span>
      </div>

      <div class="data-table-wrap" tabindex="0" aria-label="逐题回归对比表（窄屏可横向滚动）">
        <table class="data-table diff-case-table">
          <thead>
            <tr>
              <th>case_key</th>
              <th>退化维度</th>
              <th>评分结论 / 质量分</th>
              <th class="col-num">目标调用延迟</th>
              <th class="col-num">Tokens 变化</th>
              <th>首要诊断线索（规则化 Span 对比）</th>
              <th class="col-actions">回放 / 详情</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="c in filteredCases"
              :key="c.id"
              :class="{ 'is-active-row': selectedCase?.id === c.id }"
            >
              <td class="mono">
                <div class="case-key-row">
                  <strong>{{ c.caseKey }}</strong>
                  <span v-if="!c.fairComparison" class="status-tag status-tag--warning">
                    <TdIcon name="alert-triangle" :size="11" />
                    <span>非公平</span>
                  </span>
                  <span v-if="c.alignmentStatus !== 'ALIGNED'" class="micro-badge">
                    {{ c.alignmentStatus === 'BASE_ONLY' ? '仅基准' : '仅候选' }}
                  </span>
                </div>
              </td>
              <td>
                <div class="dim-pill-row">
                  <span
                    v-for="dim in c.regressedDimensions"
                    :key="dim"
                    class="status-tag status-tag--danger"
                  >
                    {{ dimensionLabel(dim) }}
                  </span>
                  <span
                    v-if="!c.anyRegressed && (c.functionalImproved || c.qualityImproved || c.reliabilityImproved)"
                    class="status-tag status-tag--success"
                  >
                    <TdIcon name="check-circle" :size="11" />
                    <span>改善</span>
                  </span>
                  <span v-else-if="!c.anyRegressed" class="cell-muted">无退化</span>
                </div>
              </td>
              <td class="mono">
                <div>
                  {{ scoreConclusionMeta(c.baseScoreConclusion).label }} →
                  <strong>{{ scoreConclusionMeta(c.candidateScoreConclusion).label }}</strong>
                </div>
                <div class="cell-sub">
                  {{ formatQualityScore(c.baseQualityScore) }} → {{ formatQualityScore(c.candidateQualityScore) }}
                  <span
                    v-if="c.qualityDelta !== null"
                    :class="c.qualityDelta < 0 ? 'delta-neg' : c.qualityDelta > 0 ? 'delta-pos' : ''"
                  >
                    ({{ formatScoreDelta(c.qualityDelta) }})
                  </span>
                </div>
              </td>
              <td class="col-num mono">
                <div>{{ formatLatency(c.baseLatencyMs) }} → {{ formatLatency(c.candidateLatencyMs) }}</div>
                <div v-if="c.latencyRatio !== null" class="cell-sub">{{ formatRatio(c.latencyRatio) }}</div>
              </td>
              <td class="col-num mono">
                <div>{{ c.baseTokens ?? '—' }} → {{ c.candidateTokens ?? '—' }}</div>
                <div v-if="c.tokenRatio !== null" class="cell-sub">{{ formatRatio(c.tokenRatio) }}</div>
              </td>
              <td>
                <div v-if="c.diagnostics?.clues?.length > 0" class="clue-preview">
                  <span v-if="c.diagnostics.primaryStep" class="micro-badge mono clue-step-badge">
                    {{ c.diagnostics.primaryStep }}
                  </span>
                  <span>{{ c.diagnostics.clues[0].summary }}</span>
                </div>
                <span v-else class="cell-muted">—</span>
              </td>
              <td class="col-actions">
                <button type="button" class="btn btn--secondary btn--sm" @click="openCaseDrawer(c)">
                  <TdIcon name="layers" :size="12" />
                  <span>诊断 / 回放</span>
                </button>
              </td>
            </tr>
            <tr v-if="filteredCases.length === 0">
              <td colspan="7" class="empty-cell">当前筛选条件下无匹配用例。</td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Case Diff & Deterministic Span Diagnostic Drawer -->
      <el-drawer
        v-model="drawerVisible"
        :title="selectedCase ? `回归诊断 · ${selectedCase.caseKey}` : '回归诊断'"
        size="min(760px, 94vw)"
      >
        <div v-if="selectedCase" class="drawer-stack">
          <div class="drawer-meta-bar">
            <span v-if="!selectedCase.fairComparison" class="status-tag status-tag--warning">
              <TdIcon name="alert-triangle" :size="12" />
              <span>case_hash 已变更（非严格公平对比）</span>
            </span>
            <span
              v-for="dim in selectedCase.regressedDimensions"
              :key="dim"
              class="status-tag status-tag--danger"
            >
              {{ dimensionLabel(dim) }}
            </span>
            <span v-if="!selectedCase.anyRegressed" class="status-tag status-tag--success">
              <TdIcon name="check-circle" :size="12" />
              <span>无退化</span>
            </span>
          </div>

          <!-- One-Click Trace Waterfall Replay Jumps (preserve full Diff filter + drawer context) -->
          <section class="trace-jump-bar" aria-label="Trace 瀑布图跳转">
            <router-link
              v-if="selectedCase.baseTraceId"
              :to="buildTraceLink(selectedCase.baseTraceId, 'base', selectedCase.diagnostics?.primaryStep)"
              class="btn btn--secondary btn--sm"
            >
              <TdIcon name="layers" :size="13" />
              <span>查看基准 Trace 瀑布图</span>
            </router-link>
            <router-link
              v-if="selectedCase.candidateTraceId"
              :to="buildTraceLink(selectedCase.candidateTraceId, 'candidate', selectedCase.diagnostics?.primaryStep)"
              class="btn btn--primary btn--sm"
            >
              <TdIcon name="layers" :size="13" />
              <span>查看候选 Trace 瀑布图</span>
            </router-link>
            <span class="trace-return-hint">跳转后点击「返回回归诊断」可保留当前筛选与抽屉</span>
          </section>

          <!-- Explicit 3-Layer Latency Breakdown: Target vs Evaluator vs End-to-End -->
          <section class="drawer-section" aria-label="耗时口径拆解">
            <div class="drawer-sec-head">
              <h3>耗时口径拆解（目标调用 vs 评分 vs 端到端）</h3>
              <span v-if="traceLoading" class="cell-muted mono">正在读取 Trace Span…</span>
            </div>

            <div class="timing-grid mono">
              <div class="timing-card timing-card--primary">
                <div class="timing-card-head">
                  <span class="kv-title">目标调用耗时</span>
                  <span class="micro-badge">性能退化判定口径</span>
                </div>
                <div class="timing-val">
                  {{ formatLatency(selectedCase.baseLatencyMs) }} →
                  <strong>{{ formatLatency(selectedCase.candidateLatencyMs) }}</strong>
                </div>
                <div class="timing-sub">
                  <span :class="deltaToneClass(selectedCase.baseLatencyMs, selectedCase.candidateLatencyMs)">
                    {{ formatMsDelta(selectedCase.baseLatencyMs, selectedCase.candidateLatencyMs) }}
                  </span>
                  <span v-if="selectedCase.latencyRatio !== null">
                    （{{ formatRatio(selectedCase.latencyRatio) }}）
                  </span>
                </div>
                <p class="timing-explain">
                  仅计入 LLM_CALL / HTTP_CALL 目标调用耗时，直接用于 PERFORMANCE 退化判定。
                </p>
              </div>

              <div class="timing-card">
                <div class="timing-card-head">
                  <span class="kv-title">评分阶段耗时</span>
                  <span class="micro-badge">EVALUATOR</span>
                </div>
                <div class="timing-val">
                  {{ formatLatency(baseTiming.evaluatorLatencyMs) }} →
                  <strong>{{ formatLatency(candidateTiming.evaluatorLatencyMs) }}</strong>
                </div>
                <div class="timing-sub">
                  <span :class="deltaToneClass(baseTiming.evaluatorLatencyMs, candidateTiming.evaluatorLatencyMs)">
                    {{ formatMsDelta(baseTiming.evaluatorLatencyMs, candidateTiming.evaluatorLatencyMs) }}
                  </span>
                </div>
                <p class="timing-explain">
                  规则断言与 LLM Judge 评分开销，计入端到端耗时，不计入目标性能退化判定。
                </p>
              </div>

              <div class="timing-card">
                <div class="timing-card-head">
                  <span class="kv-title">端到端总耗时</span>
                  <span class="micro-badge">Trace 全链路</span>
                </div>
                <div class="timing-val">
                  {{ formatLatency(baseTiming.endToEndDurationMs) }} →
                  <strong>{{ formatLatency(candidateTiming.endToEndDurationMs) }}</strong>
                </div>
                <div class="timing-sub">
                  <span :class="deltaToneClass(baseTiming.endToEndDurationMs, candidateTiming.endToEndDurationMs)">
                    {{ formatMsDelta(baseTiming.endToEndDurationMs, candidateTiming.endToEndDurationMs) }}
                  </span>
                </div>
                <p class="timing-explain">
                  与瀑布图总时长一致，含渲染、检索、重试、目标调用及评分全流程。
                </p>
              </div>
            </div>

            <p v-if="traceLoadNote" class="timing-note">{{ traceLoadNote }}</p>
            <div
              v-if="baseTiming.retrievalLatencyMs !== null || candidateTiming.retrievalLatencyMs !== null"
              class="retrieval-timing-bar mono"
            >
              <span class="kv-title">附：RAG 检索阶段（RETRIEVAL）</span>
              <span>
                {{ formatLatency(baseTiming.retrievalLatencyMs) }} →
                <strong>{{ formatLatency(candidateTiming.retrievalLatencyMs) }}</strong>
              </span>
            </div>
          </section>

          <!-- Side-by-side Non-Latency Metrics Comparison -->
          <section class="drawer-section">
            <h3>基准 vs 候选核心指标</h3>
            <div class="compare-kv-grid mono">
              <div class="compare-kv-card">
                <div class="kv-title">执行状态</div>
                <div>{{ selectedCase.baseStatus || '—' }} → <strong>{{ selectedCase.candidateStatus || '—' }}</strong></div>
              </div>
              <div class="compare-kv-card">
                <div class="kv-title">评分结论</div>
                <div>
                  {{ scoreConclusionMeta(selectedCase.baseScoreConclusion).label }} →
                  <strong>{{ scoreConclusionMeta(selectedCase.candidateScoreConclusion).label }}</strong>
                </div>
              </div>
              <div class="compare-kv-card">
                <div class="kv-title">单题质量分</div>
                <div>
                  {{ formatQualityScore(selectedCase.baseQualityScore) }} →
                  <strong>{{ formatQualityScore(selectedCase.candidateQualityScore) }}</strong>
                  ({{ formatScoreDelta(selectedCase.qualityDelta) }})
                </div>
              </div>
              <div class="compare-kv-card">
                <div class="kv-title">总 Tokens / 累计费用</div>
                <div>
                  {{ selectedCase.baseTokens ?? '—' }} →
                  <strong>{{ selectedCase.candidateTokens ?? '—' }}</strong>
                  ({{ formatRatio(selectedCase.tokenRatio) }})
                </div>
                <div class="cell-sub">
                  {{ formatCostUsd(selectedCase.baseCostUsd) }} → {{ formatCostUsd(selectedCase.candidateCostUsd) }}
                </div>
              </div>
            </div>
            <div v-if="!selectedCase.fairComparison" class="hash-diff mono">
              <div>Base case_hash: {{ selectedCase.baseCaseHash }}</div>
              <div>Cand case_hash: {{ selectedCase.candidateCaseHash }}</div>
            </div>
          </section>

          <!-- Deterministic Rule-Based Span Diagnostic Clues -->
          <section class="drawer-section">
            <div class="drawer-sec-head">
              <h3>
                规则化 Span 诊断线索
                <span v-if="selectedCase.diagnostics?.primaryStep" class="micro-badge mono clue-step-badge">
                  首要差异步骤：{{ selectedCase.diagnostics.primaryStep }}
                </span>
              </h3>
            </div>
            <p v-if="!selectedCase.diagnostics?.clues?.length" class="cell-muted">
              未检测到显著执行链路差异或失败断言线索。
            </p>
            <div v-else class="clue-list">
              <div
                v-for="(clue, idx) in selectedCase.diagnostics.clues"
                :key="`${clue.code}-${idx}`"
                class="clue-card"
              >
                <div class="clue-head">
                  <div class="clue-head-badges">
                    <span :class="statusTagClass(severityTone(clue.severity))">{{ clue.severity }}</span>
                    <span class="micro-badge mono">{{ clue.code }}</span>
                    <span v-if="clue.spanKind" class="micro-badge mono">{{ clue.spanKind }}</span>
                  </div>
                  <router-link
                    v-if="selectedCase.candidateTraceId && clue.spanKind"
                    :to="buildTraceLink(selectedCase.candidateTraceId, 'candidate', clue.spanKind)"
                    class="btn btn--ghost btn--sm clue-jump-btn"
                  >
                    <span>定位 {{ clue.spanKind }}</span>
                    <TdIcon name="chevron-right" :size="12" />
                  </router-link>
                </div>
                <p class="clue-summary">{{ clue.summary }}</p>
                <p v-if="clueRelationNote(clue, selectedCase)" class="clue-relation-note">
                  {{ clueRelationNote(clue, selectedCase) }}
                </p>
              </div>
            </div>
          </section>
        </div>
      </el-drawer>
    </template>
  </div>
</template>

<style scoped>
.panel-card {
  background-color: var(--td-bg-surface);
  border: 1px solid var(--td-border);
  border-radius: var(--radius-md);
  padding: 16px 18px;
}

.compare-meta-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 12.5px;
}

.compare-side {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.compare-arrow {
  color: var(--td-text-secondary);
  font-weight: 600;
}

/* Above-the-fold Decision Strip */
.decision-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.decision-card {
  background-color: var(--td-bg-surface);
  border: 1px solid var(--td-border);
  border-radius: var(--radius-md);
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.decision-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.decision-k {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--td-text-secondary);
}

.decision-main {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}

.decision-main strong {
  font-size: 24px;
  font-weight: 600;
  line-height: 1.15;
  color: var(--td-text-primary);
}

.decision-main-sub {
  font-size: 12.5px;
  color: var(--td-text-secondary);
}

.decision-foot {
  font-size: 12px;
  color: var(--td-text-secondary);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  line-height: 1.4;
}

.decision-reg-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.decision-reg-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-danger-border);
  background-color: var(--td-danger-bg);
  color: var(--td-danger-text);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease);
}

.decision-reg-pill:hover,
.decision-reg-pill.is-active {
  border-color: var(--td-danger);
}

.decision-zero-state {
  display: flex;
  align-items: center;
  min-height: 30px;
}

.gate-inline-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.gate-rule-select {
  flex: 1;
  min-width: 150px;
}

.gate-triggers-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.gate-triggers-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.gate-trigger-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.gate-trigger-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background-color: var(--td-bg-subtle);
  border: 1px solid var(--td-border);
}

.gate-trigger-msg {
  color: var(--td-text-primary);
  line-height: 1.45;
}

.notice-banner {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--td-border-strong);
  background-color: var(--td-bg-surface);
  color: var(--td-text-primary);
}

.notice-banner--warning {
  border-color: var(--td-warning-border);
  background-color: var(--td-warning-bg);
  color: var(--td-warning-text);
}

.notice-icon {
  flex-shrink: 0;
  margin-top: 2px;
}

.notice-content strong {
  display: block;
  font-size: 13.5px;
  font-weight: 600;
}

.notice-content p {
  margin: 4px 0 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--td-text-primary);
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 12px;
}

.metric-item {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background-color: var(--td-bg-subtle);
  border: 1px solid var(--td-border);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.metric-label {
  font-size: 12px;
  color: var(--td-text-secondary);
}

.metric-value {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.metric-delta {
  font-size: 12px;
  color: var(--td-text-secondary);
}

.delta-neg {
  color: var(--td-danger-text);
}

.delta-pos {
  color: var(--td-success-text);
}

.dim-cards-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
}

.dim-card {
  text-align: left;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-surface);
  color: var(--td-text-primary);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 4px;
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease);
}

.dim-card:hover {
  border-color: var(--td-border-strong);
}

.dim-card.is-active {
  border-color: var(--td-primary-bg);
  background-color: var(--td-bg-subtle);
}

.dim-card.has-regression .dim-card-count {
  color: var(--td-danger-text);
}

.dim-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.dim-card-title {
  font-size: 13px;
  font-weight: 600;
}

.dim-card-extra {
  font-size: 11.5px;
  color: var(--td-success-text);
}

.dim-card-count {
  font-size: 22px;
  font-weight: 600;
  line-height: 1.2;
}

.dim-card-desc {
  font-size: 11.5px;
  color: var(--td-text-secondary);
}

.section-head {
  margin-bottom: 10px;
}

.section-sub-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.table-embedded {
  border: none;
  border-radius: 0;
}

.eval-delta-table {
  min-width: 520px;
}

.diff-case-table {
  min-width: 880px;
}

.diff-case-table tbody tr.is-active-row {
  background-color: var(--td-bg-subtle);
}

.reset-filter-btn {
  margin-left: 6px;
}

.case-key-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.dim-pill-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.cell-sub {
  font-size: 12px;
  color: var(--td-text-secondary);
  margin-top: 2px;
}

.cell-muted {
  color: var(--td-text-secondary);
  font-size: 12.5px;
}

.clue-preview {
  max-width: 320px;
  font-size: 12.5px;
  line-height: 1.45;
  color: var(--td-text-primary);
}

.clue-step-badge {
  margin-right: 6px;
  margin-left: 4px;
}

.empty-cell {
  text-align: center;
  padding: 28px 16px;
  color: var(--td-text-secondary);
}

.drawer-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.drawer-meta-bar,
.trace-jump-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.trace-return-hint {
  font-size: 12px;
  color: var(--td-text-secondary);
}

.drawer-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.drawer-section h3 {
  margin: 0 0 10px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.drawer-sec-head h3 {
  margin: 0;
}

/* 3-Layer Timing Breakdown Grid */
.timing-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.timing-card {
  padding: 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.timing-card--primary {
  border-color: var(--td-border-strong);
  background-color: var(--td-bg-surface);
}

.timing-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  flex-wrap: wrap;
}

.timing-val {
  font-size: 13.5px;
  color: var(--td-text-primary);
}

.timing-sub {
  font-size: 12px;
  color: var(--td-text-secondary);
}

.timing-explain {
  margin: 2px 0 0;
  font-family: var(--font-sans);
  font-size: 11.5px;
  line-height: 1.45;
  color: var(--td-text-secondary);
}

.timing-note {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--td-warning-text);
}

.retrieval-timing-bar {
  margin-top: 8px;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.compare-kv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  font-size: 12.5px;
}

.compare-kv-card {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
}

.kv-title {
  font-size: 11.5px;
  color: var(--td-text-secondary);
  margin-bottom: 4px;
}

.timing-card-head .kv-title,
.retrieval-timing-bar .kv-title {
  margin-bottom: 0;
}

.hash-diff {
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-warning-border);
  background-color: var(--td-warning-bg);
  color: var(--td-warning-text);
  font-size: 11.5px;
  word-break: break-all;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.clue-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.clue-card {
  padding: 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.clue-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.clue-head-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.clue-jump-btn {
  padding: 2px 8px;
  height: 26px;
  font-size: 12px;
}

.clue-summary {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--td-text-primary);
}

.clue-relation-note {
  margin: 0;
  padding: 8px 10px;
  border-radius: var(--radius-xs);
  border-left: 2px solid var(--td-border-strong);
  background-color: var(--td-bg-surface);
  font-size: 12px;
  line-height: 1.5;
  color: var(--td-text-secondary);
}

@media (max-width: 1024px) {
  .decision-strip {
    grid-template-columns: 1fr;
  }

  .dim-cards-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .timing-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .dim-cards-grid,
  .compare-kv-grid {
    grid-template-columns: 1fr;
  }
}
</style>
