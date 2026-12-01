<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteDiffApi,
  getDiffDetailApi,
  listDiffCasesApi,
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
      desc: `延迟 ≥ ${r.thresholds.latencyRatioThreshold}x 且 +${r.thresholds.latencyMinDeltaMs}ms`,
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

function toggleDimension(dim: RegressionDimension) {
  if (activeDimension.value === dim) {
    activeDimension.value = 'ALL'
  } else {
    activeDimension.value = dim
    alignmentFilter.value = 'ALIGNED'
  }
}

function openCaseDrawer(item: DiffCaseItem) {
  selectedCase.value = item
  drawerVisible.value = true
}

function severityTone(severity: string): 'danger' | 'warning' | 'neutral' {
  if (severity === 'HIGH') return 'danger'
  if (severity === 'MEDIUM') return 'warning'
  return 'neutral'
}

async function fetchAll() {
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

      <!-- Inline DIFF Quality Gate Panel -->
      <section class="panel-card">
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap">
          <div style="display: flex; align-items: center; gap: 8px">
            <TdIcon name="shield-check" :size="15" />
            <strong>Diff 级质量门禁</strong>
            <span v-if="gateResults.length > 0" :class="statusTagClass(gateStatusMeta(gateResults[0].status).tone)">
              <TdIcon :name="gateStatusMeta(gateResults[0].status).icon" :size="12" />
              <span>{{ gateStatusMeta(gateResults[0].status).label }}</span>
            </span>
            <span v-else style="font-size: 12px; color: var(--td-text-secondary)">尚未执行判定</span>
          </div>
          <div style="display: flex; gap: 8px; align-items: center">
            <el-select
              v-if="diffGateRules.length > 0"
              v-model="selectedGateRuleId"
              size="small"
              placeholder="选择 DIFF 门禁规则"
              style="width: 220px"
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
        </div>
        <div v-if="gateResults.length > 0" style="margin-top: 10px; display: flex; flex-direction: column; gap: 6px">
          <div
            v-for="(t, idx) in gateResults[0].triggers"
            :key="idx"
            style="display: flex; justify-content: space-between; align-items: center; font-size: 12px; padding: 6px 10px; border-radius: 6px; background: var(--td-bg-subtle)"
          >
            <span>{{ t.message }}</span>
            <span :class="statusTagClass(t.passed ? 'success' : 'danger')">{{ t.passed ? '通过' : '拦截' }}</span>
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
            <span class="metric-label">P95 / 平均延迟</span>
            <strong class="metric-value mono">
              {{ formatLatency(report.baseP95LatencyMs) }} → {{ formatLatency(report.candidateP95LatencyMs) }}
            </strong>
            <span class="metric-delta mono">
              均 {{ formatLatency(report.baseAvgLatencyMs) }} → {{ formatLatency(report.candidateAvgLatencyMs) }}
            </span>
          </div>

          <div class="metric-item">
            <span class="metric-label">总 Tokens / 估算费用</span>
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
        <div class="data-table-wrap" style="border: none; border-radius: 0">
          <table class="data-table">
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
      <div class="view-toolbar">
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
            class="btn btn--ghost btn--sm"
            style="margin-left: 6px"
            @click="activeDimension = 'ALL'; onlyRegressed = false; fairFilter = 'ALL'; keyword = ''"
          >
            重置筛选
          </button>
        </span>
      </div>

      <div class="data-table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>case_key</th>
              <th>退化维度</th>
              <th>评分结论 / 质量分</th>
              <th class="col-num">延迟变化</th>
              <th class="col-num">Tokens 变化</th>
              <th>首要诊断线索（规则化 Span 对比）</th>
              <th class="col-actions">回放 / 详情</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in filteredCases" :key="c.id">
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
                  <span v-if="c.diagnostics.primaryStep" class="micro-badge mono" style="margin-right: 6px">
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
        size="720px"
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

          <!-- One-Click Trace Waterfall Replay Jumps -->
          <section class="trace-jump-bar">
            <router-link
              v-if="selectedCase.baseTraceId"
              :to="`/traces/${selectedCase.baseTraceId}`"
              class="btn btn--secondary btn--sm"
            >
              <TdIcon name="layers" :size="13" />
              <span>查看基准 Trace 瀑布图</span>
            </router-link>
            <router-link
              v-if="selectedCase.candidateTraceId"
              :to="`/traces/${selectedCase.candidateTraceId}`"
              class="btn btn--primary btn--sm"
            >
              <TdIcon name="layers" :size="13" />
              <span>查看候选 Trace 瀑布图</span>
            </router-link>
          </section>

          <!-- Side-by-side Metrics Comparison -->
          <section class="drawer-section">
            <h3>基准 vs 候选指标对比</h3>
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
                <div class="kv-title">延迟</div>
                <div>
                  {{ formatLatency(selectedCase.baseLatencyMs) }} →
                  <strong>{{ formatLatency(selectedCase.candidateLatencyMs) }}</strong>
                  ({{ formatRatio(selectedCase.latencyRatio) }})
                </div>
              </div>
              <div class="compare-kv-card">
                <div class="kv-title">总 Tokens</div>
                <div>
                  {{ selectedCase.baseTokens ?? '—' }} →
                  <strong>{{ selectedCase.candidateTokens ?? '—' }}</strong>
                  ({{ formatRatio(selectedCase.tokenRatio) }})
                </div>
              </div>
              <div class="compare-kv-card">
                <div class="kv-title">估算费用</div>
                <div>
                  {{ formatCostUsd(selectedCase.baseCostUsd) }} →
                  <strong>{{ formatCostUsd(selectedCase.candidateCostUsd) }}</strong>
                  ({{ formatRatio(selectedCase.costRatio) }})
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
            <h3>
              规则化 Span 诊断线索
              <span v-if="selectedCase.diagnostics?.primaryStep" class="micro-badge mono" style="margin-left: 6px">
                首要差异步骤：{{ selectedCase.diagnostics.primaryStep }}
              </span>
            </h3>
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
                  <span :class="statusTagClass(severityTone(clue.severity))">{{ clue.severity }}</span>
                  <span class="micro-badge mono">{{ clue.code }}</span>
                  <span v-if="clue.spanKind" class="micro-badge mono">{{ clue.spanKind }}</span>
                </div>
                <p class="clue-summary">{{ clue.summary }}</p>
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

.drawer-section h3 {
  margin: 0 0 10px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--td-text-primary);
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
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.clue-head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.clue-summary {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--td-text-primary);
}

@media (max-width: 1024px) {
  .dim-cards-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .dim-cards-grid,
  .compare-kv-grid {
    grid-template-columns: 1fr;
  }
}
</style>
