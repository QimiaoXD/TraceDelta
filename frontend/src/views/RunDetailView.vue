<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  cancelRunApi,
  deleteRunApi,
  getRunDetailApi,
  getRunRagMetricsApi,
  getRunScoreBreakdownApi,
  isActiveRunStatus,
  listResultAttemptsApi,
  listResultScoresApi,
  listRunResultsApi,
  rescoreRunApi,
  type EvalAttemptItem,
  type EvalResultItem,
  type EvalResultStatus,
  type EvalRunDetail,
  type EvalScoreConclusion,
  type EvalScoreItem,
  type EvaluatorBreakdownItem,
  type RagRunMetrics,
} from '../api/run'
import {
  evaluateGateApi,
  listGateResultsApi,
  type GateResultView,
} from '../api/gate'
import { useConsoleDataStore } from '../stores/consoleData'
import { getResultTraceApi, type TraceDetail } from '../api/trace'
import TdIcon from '../components/TdIcon.vue'
import TraceWaterfall from '../components/TraceWaterfall.vue'
import { copyText, formatDateTime, prettyJson } from '../utils/format'
import {
  attemptStatusMeta,
  costAccountingLabel,
  formatBudgetReason,
  formatCostUsd,
  formatLatency,
  formatPercent,
  formatQualityScore,
  gateStatusMeta,
  resultStatusMeta,
  retrievalModeLabel,
  runStatusMeta,
  scoreConclusionMeta,
  statusTagClass,
} from '../utils/runFormat'

const route = useRoute()
const router = useRouter()
const store = useConsoleDataStore()

const runId = computed(() => Number(route.params.id))

const run = ref<EvalRunDetail | null>(null)
const results = ref<EvalResultItem[]>([])
const breakdown = ref<EvaluatorBreakdownItem[]>([])
const ragMetrics = ref<RagRunMetrics | null>(null)
const gateResults = ref<GateResultView[]>([])
const selectedGateRuleId = ref<number | null>(null)
const gating = ref(false)
const runGateRules = computed(() => store.gateRules.filter((r) => r.scope === 'RUN'))

const rescoreDialogVisible = ref(false)
const rescoring = ref(false)
const rescoreForm = reactive({
  name: '',
  ruleEvalEnabled: true,
  llmJudgeEnabled: false,
  judgeProviderId: null as number | null,
  judgePassMinRawScore: 4,
  judgePromptTemplate: '',
})
const loading = ref(false)
const loadError = ref('')
const cancelling = ref(false)
const deleting = ref(false)
const showSnapshot = ref(false)
const liveAnnouncement = ref('')

const resultFilter = ref<'ALL' | EvalResultStatus>('ALL')
const scoreFilter = ref<'ALL' | EvalScoreConclusion>('ALL')
const keyword = ref('')

const drawerVisible = ref(false)
const drawerTab = ref<'scores' | 'trace' | 'attempts'>('trace')
const selectedResult = ref<EvalResultItem | null>(null)
const scores = ref<EvalScoreItem[]>([])
const scoresLoading = ref(false)
const scoresError = ref('')
const attempts = ref<EvalAttemptItem[]>([])
const attemptsLoading = ref(false)
const attemptsError = ref('')
const traceDetail = ref<TraceDetail | null>(null)
const traceLoading = ref(false)
const traceError = ref('')

let pollTimer: number | null = null

const isActive = computed(() => (run.value ? isActiveRunStatus(run.value.status) : false))

const progressPercent = computed(() => {
  if (!run.value || run.value.totalCases <= 0) return 0
  return Math.min(100, Math.round((run.value.completedCases / run.value.totalCases) * 100))
})

const filteredResults = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return results.value.filter((item) => {
    if (resultFilter.value !== 'ALL' && item.status !== resultFilter.value) {
      return false
    }
    if (scoreFilter.value !== 'ALL' && item.scoreConclusion !== scoreFilter.value) {
      return false
    }
    if (!q) return true
    return (
      item.caseKey.toLowerCase().includes(q) ||
      (item.errorType || '').toLowerCase().includes(q) ||
      (item.outputText || '').toLowerCase().includes(q)
    )
  })
})

const scoreFilterOptions: { key: 'ALL' | EvalScoreConclusion; label: string }[] = [
  { key: 'ALL', label: '全部评分' },
  { key: 'PASSED', label: '通过' },
  { key: 'FAILED', label: '不通过' },
  { key: 'UNSCORED', label: '未评分' },
]

const resultFilterOptions: { key: 'ALL' | EvalResultStatus; label: string }[] = [
  { key: 'ALL', label: '全部' },
  { key: 'EXEC_SUCCEEDED', label: '执行成功' },
  { key: 'EXEC_FAILED', label: '执行失败' },
  { key: 'SKIPPED', label: '已跳过' },
  { key: 'PENDING', label: '待执行' },
]

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function syncPolling() {
  if (isActive.value) {
    if (pollTimer === null) {
      pollTimer = window.setInterval(() => {
        fetchAll(true)
      }, 2000)
    }
  } else {
    stopPolling()
  }
}

async function fetchAll(silent = false) {
  if (!silent) {
    loading.value = true
    loadError.value = ''
  }
  try {
    const [detail, resultList, breakdownList, gateResList] = await Promise.all([
      getRunDetailApi(runId.value),
      listRunResultsApi(runId.value),
      getRunScoreBreakdownApi(runId.value),
      listGateResultsApi({ scope: 'RUN', targetId: runId.value }),
    ])
    run.value = detail
    results.value = resultList
    breakdown.value = breakdownList
    gateResults.value = gateResList
    if (detail.targetType === 'RAG') {
      try {
        ragMetrics.value = await getRunRagMetricsApi(runId.value)
      } catch {
        ragMetrics.value = null
      }
    } else {
      ragMetrics.value = null
    }
    if (!store.gateRulesLoaded) {
      await store.fetchGateRules().catch(() => undefined)
    }
    if (!selectedGateRuleId.value && runGateRules.value.length > 0) {
      selectedGateRuleId.value = runGateRules.value[0].id
    }
    store.rememberRunName(detail.id, detail.name)
    syncPolling()
  } catch (err) {
    if (!silent) {
      loadError.value = err instanceof Error ? err.message : '加载评测详情失败'
    }
  } finally {
    if (!silent) {
      loading.value = false
    }
  }
}

async function handleCancel() {
  if (!run.value || cancelling.value) return
  try {
    await ElMessageBox.confirm(
      '确认取消当前评测任务？在途请求将自然完成，剩余待执行用例将标记为 SKIPPED。',
      '取消评测任务',
      {
        type: 'warning',
        confirmButtonText: '确认取消',
        cancelButtonText: '继续运行',
      },
    )
  } catch {
    return
  }

  cancelling.value = true
  try {
    run.value = await cancelRunApi(run.value.id)
    ElMessage.success('已发送取消指令，等待在途用例收尾')
    liveAnnouncement.value = '已请求取消当前评测任务'
    await fetchAll(true)
  } finally {
    cancelling.value = false
  }
}

async function handleDelete() {
  if (!run.value || deleting.value || isActive.value) return
  try {
    await ElMessageBox.confirm(
      `确认删除评测任务「${run.value.name}」？其下 ${run.value.totalCases} 条用例结果与全部 EvalAttempt 尝试记录将一并清除，此操作不可撤销。`,
      '删除评测任务',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }

  deleting.value = true
  try {
    const id = run.value.id
    const name = run.value.name
    await deleteRunApi(id)
    store.removeRunCache(id)
    stopPolling()
    ElMessage.success(`已删除评测任务「${name}」`)
    router.push('/runs')
  } finally {
    deleting.value = false
  }
}

async function openInspector(item: EvalResultItem, initialTab: 'scores' | 'trace' | 'attempts' = 'scores') {
  selectedResult.value = item
  drawerTab.value = initialTab
  drawerVisible.value = true
  scores.value = []
  scoresError.value = ''
  scoresLoading.value = true
  attempts.value = []
  attemptsError.value = ''
  attemptsLoading.value = true
  traceDetail.value = null
  traceError.value = ''
  traceLoading.value = true

  await Promise.all([
    listResultScoresApi(runId.value, item.id)
      .then((res) => {
        scores.value = res
      })
      .catch((err) => {
        scoresError.value = err instanceof Error ? err.message : '加载评分明细失败'
      })
      .finally(() => {
        scoresLoading.value = false
      }),
    listResultAttemptsApi(runId.value, item.id)
      .then((res) => {
        attempts.value = res
      })
      .catch((err) => {
        attemptsError.value = err instanceof Error ? err.message : '加载尝试记录失败'
      })
      .finally(() => {
        attemptsLoading.value = false
      }),
    getResultTraceApi(runId.value, item.id)
      .then((res) => {
        traceDetail.value = res
      })
      .catch((err) => {
        traceError.value = err instanceof Error ? err.message : '加载 Trace 链路失败'
      })
      .finally(() => {
        traceLoading.value = false
      }),
  ])
}

function goCompareFromRun() {
  if (!run.value) return
  router.push({ path: '/diffs', query: { baseRunId: String(run.value.id) } })
}

async function openRescoreDialog() {
  if (!run.value) return
  rescoreForm.name = `[L2重评] ${run.value.name}`
  rescoreForm.ruleEvalEnabled = true
  rescoreForm.llmJudgeEnabled = false
  rescoreForm.judgePassMinRawScore = 4
  rescoreForm.judgePromptTemplate = ''
  if (!store.providersLoaded) {
    await store.fetchProviders().catch(() => undefined)
  }
  rescoreForm.judgeProviderId = store.providers[0]?.id ?? null
  rescoreDialogVisible.value = true
}

async function handleRescoreSubmit() {
  if (!run.value || rescoring.value) return
  if (!rescoreForm.ruleEvalEnabled && !rescoreForm.llmJudgeEnabled) {
    ElMessage.warning('L2 离线重评至少需启用规则评分或 LLM-as-a-Judge 之一')
    return
  }
  if (rescoreForm.llmJudgeEnabled && !rescoreForm.judgeProviderId) {
    ElMessage.warning('启用 LLM-as-a-Judge 必须选择裁判模型渠道')
    return
  }
  rescoring.value = true
  try {
    const created = await rescoreRunApi(run.value.id, {
      name: rescoreForm.name.trim() || undefined,
      ruleEvalEnabled: rescoreForm.ruleEvalEnabled,
      llmJudgeEnabled: rescoreForm.llmJudgeEnabled,
      judgeProviderId: rescoreForm.llmJudgeEnabled ? rescoreForm.judgeProviderId : null,
      judgePassMinRawScore: rescoreForm.llmJudgeEnabled ? rescoreForm.judgePassMinRawScore : undefined,
      judgePromptTemplate: rescoreForm.llmJudgeEnabled ? rescoreForm.judgePromptTemplate.trim() || undefined : undefined,
    })
    rescoreDialogVisible.value = false
    store.rememberRunName(created.id, created.name)
    ElMessage.success(`L2 离线重评任务「${created.name}」已启动（零目标 API 调用）`)
    router.push(`/runs/${created.id}`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '发起 L2 离线重评失败')
  } finally {
    rescoring.value = false
  }
}

async function handleRunGate() {
  if (!run.value || !selectedGateRuleId.value || gating.value) return
  gating.value = true
  try {
    const res = await evaluateGateApi({
      ruleId: selectedGateRuleId.value,
      scope: 'RUN',
      targetId: run.value.id,
    })
    gateResults.value = [res, ...gateResults.value]
    ElMessage[res.status === 'PASSED' ? 'success' : 'warning'](
      `质量门禁判定完成：${gateStatusMeta(res.status).label}`,
    )
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '执行质量门禁失败')
  } finally {
    gating.value = false
  }
}

async function copyCaseHash(hash: string) {
  await copyText(hash, '已复制 case_hash')
  liveAnnouncement.value = '已复制完整 case_hash'
}

watch(runId, () => {
  stopPolling()
  fetchAll(false)
})

onMounted(() => {
  fetchAll(false)
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<template>
  <div class="view-stack">
    <div class="sr-only" aria-live="polite">{{ liveAnnouncement }}</div>

    <div v-if="loadError" class="error-banner" role="alert">
      <span class="error-banner-body">
        <TdIcon name="alert-circle" :size="15" />
        <span>{{ loadError }}</span>
      </span>
      <button type="button" class="btn btn--secondary btn--sm" @click="fetchAll(false)">
        <TdIcon name="refresh" :size="13" />
        <span>重试</span>
      </button>
    </div>

    <template v-else-if="run">
      <header class="view-header">
        <div class="view-title-group">
          <h1 class="view-title">{{ run.name }}</h1>
          <span :class="statusTagClass(runStatusMeta(run.status).tone)">
            <TdIcon :name="runStatusMeta(run.status).icon" :size="12" />
            <span>{{ runStatusMeta(run.status).label }}</span>
          </span>
          <span v-if="isActive" class="micro-badge mono">
            <TdIcon name="refresh" :size="12" />
            <span>每 2 秒自动轮询</span>
          </span>
        </div>

        <div class="view-actions">
          <button
            v-if="!isActive"
            type="button"
            class="btn btn--secondary"
            @click="openRescoreDialog"
          >
            <TdIcon name="refresh" :size="14" />
            <span>L2 离线重评</span>
          </button>
          <button
            v-if="!isActive"
            type="button"
            class="btn btn--primary"
            @click="goCompareFromRun"
          >
            <TdIcon name="git-compare" :size="14" />
            <span>发起回归对比</span>
          </button>
          <button
            v-if="isActive"
            type="button"
            class="btn btn--secondary"
            :disabled="cancelling || run.cancelRequested"
            @click="handleCancel"
          >
            <TdIcon name="x" :size="14" />
            <span>{{ run.cancelRequested ? '取消中…' : '取消任务' }}</span>
          </button>
          <button
            v-else
            type="button"
            class="btn btn--secondary"
            :disabled="deleting"
            @click="handleDelete"
          >
            <TdIcon name="trash" :size="14" />
            <span>{{ deleting ? '删除中…' : '删除记录' }}</span>
          </button>
          <button type="button" class="btn btn--secondary" :disabled="loading" @click="fetchAll(false)">
            <TdIcon name="refresh" :size="14" />
            <span>刷新</span>
          </button>
        </div>
      </header>

      <!-- L2 Rescore Lineage Banner -->
      <div v-if="run.runType === 'RESCORE' && run.sourceRunId" class="notice-banner" role="status">
        <TdIcon name="refresh" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>
            L2 离线重评任务（复用源任务
            <router-link :to="`/runs/${run.sourceRunId}`" style="text-decoration: underline">#{{ run.sourceRunId }}</router-link>
            历史输出 · 零目标 API 调用）
          </strong>
          <p>本任务仅重新执行配置的规则断言 / LLM-as-a-Judge 评分器，源任务记录与评分快照保持完全不可变。</p>
        </div>
      </div>

      <!-- RAG Retrieval Metrics Strip -->
      <section v-if="run.targetType === 'RAG' && ragMetrics" class="panel-card">
        <div style="display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px">
          <div>
            <strong>RAG 检索指标（{{ retrievalModeLabel(ragMetrics.retrievalMode) }} · Top-{{ ragMetrics.topK }}）</strong>
            <span class="mono" style="margin-left: 8px; font-size: 12px; color: var(--td-text-secondary)">
              知识库：{{ ragMetrics.corpusName || `#${ragMetrics.corpusId}` }} · 已评估 {{ ragMetrics.evaluatedCases }} 题
            </span>
          </div>
          <div class="mono" style="display: flex; gap: 18px; font-size: 13px">
            <span>Hit@K: <strong>{{ formatPercent(ragMetrics.hitRateAtK) }}</strong></span>
            <span>Recall@K: <strong>{{ formatPercent(ragMetrics.avgRecallAtK) }}</strong></span>
            <span>MRR: <strong>{{ formatQualityScore(ragMetrics.mrr) }}</strong></span>
            <span>检索均耗时: <strong>{{ formatLatency(ragMetrics.avgRetrievalLatencyMs) }}</strong></span>
          </div>
        </div>
      </section>

      <!-- Inline RUN Quality Gate Panel -->
      <section v-if="!isActive" class="panel-card">
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap">
          <div style="display: flex; align-items: center; gap: 8px">
            <TdIcon name="shield-check" :size="15" />
            <strong>Run 级质量门禁</strong>
            <span v-if="gateResults.length > 0" :class="statusTagClass(gateStatusMeta(gateResults[0].status).tone)">
              <TdIcon :name="gateStatusMeta(gateResults[0].status).icon" :size="12" />
              <span>{{ gateStatusMeta(gateResults[0].status).label }}</span>
            </span>
            <span v-else style="font-size: 12px; color: var(--td-text-secondary)">尚未执行判定</span>
          </div>
          <div style="display: flex; gap: 8px; align-items: center">
            <el-select
              v-if="runGateRules.length > 0"
              v-model="selectedGateRuleId"
              size="small"
              placeholder="选择 RUN 门禁规则"
              style="width: 220px"
            >
              <el-option v-for="r in runGateRules" :key="r.id" :label="r.name" :value="r.id" />
            </el-select>
            <button
              v-if="runGateRules.length > 0"
              type="button"
              class="btn btn--secondary btn--sm"
              :disabled="!selectedGateRuleId || gating"
              @click="handleRunGate"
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

      <!-- Honest Engineering Disclosures (rendered strictly from real backend flags) -->
      <div v-if="run.interruptedAttemptCount > 0" class="notice-banner notice-banner--warning" role="status">
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>包含 {{ run.interruptedAttemptCount }} 次进程中断恢复记录（At-Least-Once 语义）</strong>
          <p>
            已持久化成功的用例未被重复调度；进程中断瞬间处于运行中的尝试已标记为
            <code class="mono">INTERRUPTED_UNKNOWN</code>
            并按总重试上限受控重试，若上游模型在中断前已返回并计费，可能产生重复费用。
          </p>
        </div>
      </div>

      <div v-if="run.budgetExceeded" class="notice-banner notice-banner--warning" role="status">
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>预算熔断已触发：{{ formatBudgetReason(run.budgetExceededReason) }}</strong>
          <p>
            系统在超限后已停止派发新用例，共有 <span class="mono">{{ run.skippedCases }}</span> 条待执行用例标记为
            <code class="mono">SKIPPED</code>。触发瞬间已在途并发执行中的目标/Judge 调用会自然完成并全额计入账本，因此最终累计费用或 Tokens 可能略高于预算上限。
          </p>
        </div>
      </div>

      <div v-if="run.rateLimitDegraded" class="notice-banner" role="status">
        <TdIcon name="info" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>Redis 限流已自动降级为本机内存令牌桶</strong>
          <p>执行期间检测到 Redis 不可用，已平滑切换至本地令牌桶继续保障渠道限流，未中断评测批次。</p>
        </div>
      </div>

      <div v-if="run.traceIncomplete" class="notice-banner notice-banner--warning" role="status">
        <TdIcon name="alert-triangle" :size="16" class="notice-icon" />
        <div class="notice-content">
          <strong>诊断 Trace 不完整（有界队列背压丢弃 {{ run.traceDroppedCount }} 条 Span）</strong>
          <p>
            为防止内存耗尽，部分诊断链路记录在异步写入队列满且同步回退失败后被丢弃；核心评测结果与
            <code class="mono">EvalAttempt</code> 记录均已同步落库，不受影响。
          </p>
        </div>
      </div>

      <!-- Progress & Real Metrics Panel -->
      <section class="panel-card">
        <div class="progress-head">
          <span class="progress-label">
            执行进度 <strong class="mono">{{ run.completedCases }} / {{ run.totalCases }}</strong>
            （<span class="mono">{{ progressPercent }}%</span>）
          </span>
          <span class="progress-meta mono">
            开始：{{ formatDateTime(run.startedAt) }} · 结束：{{ formatDateTime(run.finishedAt) }}
          </span>
        </div>
        <div
          class="progress-track"
          role="progressbar"
          :aria-valuenow="progressPercent"
          aria-valuemin="0"
          aria-valuemax="100"
        >
          <div class="progress-fill" :style="{ width: `${progressPercent}%` }" />
        </div>

        <div class="metrics-grid">
          <div class="metric-item">
            <span class="metric-label">评分通过率（AND）</span>
            <strong class="metric-value mono">
              {{ run.scoredCases > 0 ? formatPercent(run.passRate) : '未评分' }}
              <span v-if="run.scoredCases > 0" class="metric-sub">
                ({{ run.passedCases }}/{{ run.scoredCases }})
              </span>
            </strong>
          </div>
          <div class="metric-item">
            <span class="metric-label">平均质量分</span>
            <strong class="metric-value mono">
              {{ run.scoredCases > 0 ? formatQualityScore(run.avgQualityScore) : '—' }}
            </strong>
          </div>
          <div class="metric-item">
            <span class="metric-label">执行成功 / 失败</span>
            <strong class="metric-value mono">
              {{ run.succeededCases }} / {{ run.failedCases }}
              <span v-if="run.skippedCases > 0" class="metric-sub">(跳 {{ run.skippedCases }})</span>
            </strong>
          </div>
          <div class="metric-item">
            <span class="metric-label">平均 / P95 延迟</span>
            <strong class="metric-value mono">
              {{ formatLatency(run.avgLatencyMs) }} / {{ formatLatency(run.p95LatencyMs) }}
            </strong>
          </div>
          <div class="metric-item">
            <span class="metric-label">总 Tokens（入 / 出）</span>
            <strong class="metric-value mono">
              {{ (run.totalInputTokens + run.totalOutputTokens).toLocaleString() }}
              <span class="metric-sub">({{ run.totalInputTokens }}/{{ run.totalOutputTokens }})</span>
            </strong>
          </div>
          <div class="metric-item">
            <span class="metric-label">
              费用
              <span v-if="costAccountingLabel(run.costAccountingStatus)" class="metric-sub">
                ({{ costAccountingLabel(run.costAccountingStatus) }})
              </span>
            </span>
            <strong class="metric-value mono">
              <template v-if="run.costAccountingStatus === 'UNKNOWN'">未知 (缺少定价)</template>
              <template v-else>{{ formatCostUsd(run.totalCostUsd) }}</template>
            </strong>
            <span
              v-if="(run.judgeInputTokens ?? 0) > 0 || (run.embeddingInputTokens ?? 0) > 0"
              class="metric-sub mono"
            >
              目标 {{ (run.targetInputTokens ?? 0) + (run.targetOutputTokens ?? 0) }} / Judge {{ (run.judgeInputTokens ?? 0) + (run.judgeOutputTokens ?? 0) }}<template v-if="(run.embeddingInputTokens ?? 0) > 0"> / Emb {{ run.embeddingInputTokens }}</template> tok
            </span>
          </div>
        </div>
      </section>

      <!-- Per-Evaluator Score Breakdown (distinguishes format vs content failures) -->
      <section v-if="breakdown.length > 0" class="panel-card">
        <div class="breakdown-head">
          <h2 class="section-sub-title">各断言类型通过率分布</h2>
          <span class="cell-muted mono">共 {{ breakdown.length }} 类规则评分器</span>
        </div>
        <div class="breakdown-grid">
          <div v-for="b in breakdown" :key="b.evaluatorType" class="breakdown-item">
            <div class="breakdown-top">
              <span class="micro-badge mono">{{ b.evaluatorType }}</span>
              <span class="mono breakdown-rate">{{ formatPercent(b.passRate) }}</span>
            </div>
            <div class="breakdown-bar-track">
              <div
                class="breakdown-bar-fill"
                :style="{ width: `${Math.round((Number(b.passRate || 0)) * 100)}%` }"
              />
            </div>
            <div class="breakdown-meta mono">
              <span>通过 {{ b.passedCount }} / {{ b.totalCount }}</span>
              <span>均分 {{ formatQualityScore(b.avgScore) }}</span>
            </div>
          </div>
        </div>
      </section>

      <!-- Collapsible Frozen Snapshot -->
      <section class="panel-card">
        <div class="snapshot-header">
          <div class="snapshot-summary">
            <span class="micro-badge">冻结快照</span>
            <span class="mono snapshot-meta">
              {{ run.datasetNameSnapshot }} v{{ run.datasetVersionNo }} · {{ run.providerNameSnapshot }} / {{ run.modelSnapshot }} · 并发 {{ run.concurrency }} · 最多 {{ run.maxAttempts }} 次尝试 · 限流 {{ run.rateLimitPerSec }}/s (burst {{ run.rateLimitBurst }})
            </span>
          </div>
          <button
            type="button"
            class="btn btn--ghost btn--sm"
            :aria-expanded="showSnapshot"
            @click="showSnapshot = !showSnapshot"
          >
            <TdIcon :name="showSnapshot ? 'chevron-down' : 'chevron-right'" :size="13" />
            <span>{{ showSnapshot ? '收起配置快照' : '查看完整快照' }}</span>
          </button>
        </div>

        <div v-if="showSnapshot" class="snapshot-body">
          <div class="snapshot-kv-grid mono">
            <div><span class="kv-k">目标类型：</span>{{ run.targetType }}</div>
            <div><span class="kv-k">请求超时：</span>{{ run.requestTimeoutMs }} ms</div>
            <div><span class="kv-k">费用预算：</span>{{ run.maxCostUsd !== null ? formatCostUsd(run.maxCostUsd) : '不限' }}</div>
            <div><span class="kv-k">Token 预算：</span>{{ run.maxTotalTokens !== null ? run.maxTotalTokens.toLocaleString() : '不限' }}</div>
            <div><span class="kv-k">退避基数：</span>{{ run.retryBaseDelayMs }} ms – {{ run.retryMaxDelayMs }} ms</div>
            <div><span class="kv-k">状态说明：</span>{{ run.statusReason || '—' }}</div>
          </div>
          <pre class="code-block mono">{{ prettyJson(run.targetConfigSnapshotJson) }}</pre>
        </div>
      </section>

      <!-- Results Table -->
      <div class="view-toolbar">
        <div class="view-toolbar-group">
          <div class="seg-control seg-control--sm" role="group" aria-label="按用例状态筛选">
            <button
              v-for="opt in resultFilterOptions"
              :key="opt.key"
              type="button"
              class="seg-btn"
              :class="{ 'is-active': resultFilter === opt.key }"
              :aria-pressed="resultFilter === opt.key"
              @click="resultFilter = opt.key"
            >
              {{ opt.label }}
            </button>
          </div>

          <div class="seg-control seg-control--sm" role="group" aria-label="按评分结论筛选">
            <button
              v-for="opt in scoreFilterOptions"
              :key="opt.key"
              type="button"
              class="seg-btn"
              :class="{ 'is-active': scoreFilter === opt.key }"
              :aria-pressed="scoreFilter === opt.key"
              @click="scoreFilter = opt.key"
            >
              {{ opt.label }}
            </button>
          </div>

          <div class="search-box">
            <TdIcon name="search" :size="14" class="search-box-icon" />
            <input
              v-model="keyword"
              type="search"
              class="search-box-input"
              placeholder="按 case_key、输出或错误搜索…"
              aria-label="搜索用例执行结果"
            />
            <button
              v-if="keyword"
              type="button"
              class="search-box-clear"
              aria-label="清空搜索"
              @click="keyword = ''"
            >
              <TdIcon name="x" :size="12" />
            </button>
          </div>
        </div>
        <span class="view-count mono">
          {{ filteredResults.length }} / {{ results.length }} 条用例
        </span>
      </div>

      <div class="data-table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>case_key</th>
              <th>执行状态</th>
              <th>评分 / 质量分</th>
              <th class="col-num">尝试次数</th>
              <th class="col-num">延迟</th>
              <th class="col-num">Tokens / 费用</th>
              <th>输出 / 错误摘要</th>
              <th class="col-actions">详情</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in filteredResults" :key="item.id">
              <td class="mono">
                <div class="case-key-cell">{{ item.caseKey }}</div>
                <div class="cell-sub">{{ item.caseHash.slice(0, 10) }}</div>
              </td>
              <td>
                <span :class="statusTagClass(resultStatusMeta(item.status).tone)">
                  <TdIcon :name="resultStatusMeta(item.status).icon" :size="12" />
                  <span>{{ resultStatusMeta(item.status).label }}</span>
                </span>
              </td>
              <td>
                <span :class="statusTagClass(scoreConclusionMeta(item.scoreConclusion).tone)">
                  <TdIcon :name="scoreConclusionMeta(item.scoreConclusion).icon" :size="12" />
                  <span>{{ scoreConclusionMeta(item.scoreConclusion).label }}</span>
                </span>
                <div v-if="item.assertionTotal > 0" class="cell-sub mono">
                  {{ formatQualityScore(item.qualityScore) }} · {{ item.assertionPassed }}/{{ item.assertionTotal }}
                </div>
              </td>
              <td class="col-num mono">
                <span>{{ item.attemptCount }}</span>
                <span
                  v-if="item.hasInterruptedUnknown"
                  class="status-tag status-tag--warning"
                  style="margin-left: 6px"
                >
                  中断恢复
                </span>
              </td>
              <td class="col-num mono">{{ formatLatency(item.latencyMs) }}</td>
              <td class="col-num mono">
                <div>{{ (item.inputTokens + item.outputTokens).toLocaleString() }}</div>
                <div class="cell-sub">{{ formatCostUsd(item.estimatedCostUsd) }}</div>
              </td>
              <td>
                <div v-if="item.outputText" class="output-preview">{{ item.outputText }}</div>
                <div v-else-if="item.errorType" class="error-preview mono">
                  {{ item.errorType }}: {{ item.errorMessage }}
                </div>
                <span v-else class="cell-muted">—</span>
              </td>
              <td class="col-actions">
                <button
                  type="button"
                  class="btn btn--secondary btn--sm"
                  @click="openInspector(item, item.assertionTotal > 0 ? 'scores' : 'trace')"
                >
                  <TdIcon name="layers" :size="12" />
                  <span>评分 / 链路</span>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Case, Trace Waterfall & EvalAttempt Inspector Drawer -->
      <el-drawer
        v-model="drawerVisible"
        :title="selectedResult ? `用例详情 · ${selectedResult.caseKey}` : '用例详情'"
        size="720px"
      >
        <div v-if="selectedResult" class="drawer-stack">
          <div class="drawer-meta-bar">
            <span :class="statusTagClass(resultStatusMeta(selectedResult.status).tone)">
              <TdIcon :name="resultStatusMeta(selectedResult.status).icon" :size="12" />
              <span>{{ resultStatusMeta(selectedResult.status).label }}</span>
            </span>
            <span :class="statusTagClass(scoreConclusionMeta(selectedResult.scoreConclusion).tone)">
              <TdIcon :name="scoreConclusionMeta(selectedResult.scoreConclusion).icon" :size="12" />
              <span>
                {{ scoreConclusionMeta(selectedResult.scoreConclusion).label }}
                <template v-if="selectedResult.assertionTotal > 0">
                  · {{ formatQualityScore(selectedResult.qualityScore) }} ({{ selectedResult.assertionPassed }}/{{ selectedResult.assertionTotal }})
                </template>
              </span>
            </span>
            <button
              type="button"
              class="code-pill code-pill--copy"
              title="复制完整 case_hash"
              @click="copyCaseHash(selectedResult.caseHash)"
            >
              <TdIcon name="copy" :size="12" class="code-pill-icon" />
              <span class="code-pill-text">{{ selectedResult.caseHash.slice(0, 16) }}…</span>
            </button>
            <router-link
              v-if="selectedResult.traceId"
              :to="`/traces/${selectedResult.traceId}`"
              class="btn btn--secondary btn--sm"
              style="margin-left: auto"
            >
              <TdIcon name="layers" :size="12" />
              <span>全屏 Trace 回放</span>
            </router-link>
          </div>

          <section v-if="selectedResult.outputText" class="drawer-section">
            <h3>目标输出</h3>
            <pre class="code-block">{{ selectedResult.outputText }}</pre>
          </section>

          <section v-if="selectedResult.errorType" class="drawer-section">
            <h3>错误信息</h3>
            <div class="error-banner" role="alert">
              <span class="error-banner-body mono">
                <TdIcon name="alert-circle" :size="14" />
                <span>{{ selectedResult.errorType }} — {{ selectedResult.errorMessage }}</span>
              </span>
            </div>
          </section>

          <div class="seg-control seg-control--sm" role="tablist" aria-label="检查视图切换">
            <button
              type="button"
              role="tab"
              class="seg-btn"
              :class="{ 'is-active': drawerTab === 'scores' }"
              :aria-selected="drawerTab === 'scores'"
              @click="drawerTab = 'scores'"
            >
              评分明细（{{ scores.length }}）
            </button>
            <button
              type="button"
              role="tab"
              class="seg-btn"
              :class="{ 'is-active': drawerTab === 'trace' }"
              :aria-selected="drawerTab === 'trace'"
              @click="drawerTab = 'trace'"
            >
              Trace 瀑布图（{{ traceDetail?.spans.length ?? 0 }}）
            </button>
            <button
              type="button"
              role="tab"
              class="seg-btn"
              :class="{ 'is-active': drawerTab === 'attempts' }"
              :aria-selected="drawerTab === 'attempts'"
              @click="drawerTab = 'attempts'"
            >
              EvalAttempt 时间线（{{ attempts.length }}）
            </button>
          </div>

          <section v-if="drawerTab === 'scores'" class="drawer-section">
            <h3>规则评分明细（AND 通过口径）</h3>
            <p v-if="scoresLoading" class="cell-muted">正在加载评分记录…</p>
            <div v-else-if="scoresError" class="error-banner" role="alert">{{ scoresError }}</div>
            <p v-else-if="scores.length === 0" class="cell-muted">
              无评分记录（任务关闭了规则评分、用例未配置断言或尚未执行成功）。
            </p>
            <div v-else class="attempt-list">
              <div v-for="sc in scores" :key="sc.id" class="attempt-card">
                <div class="attempt-head">
                  <span class="mono attempt-no">#{{ sc.assertionIndex }}</span>
                  <span class="micro-badge mono">{{ sc.evaluatorType }}</span>
                  <span :class="statusTagClass(sc.passed ? 'success' : 'danger')">
                    <TdIcon :name="sc.passed ? 'check-circle' : 'alert-circle'" :size="11" />
                    <span>{{ sc.passed ? '通过' : '不通过' }}</span>
                  </span>
                  <span class="mono attempt-latency">分值 {{ formatQualityScore(sc.score) }}</span>
                </div>
                <p v-if="sc.reason" class="score-reason">{{ sc.reason }}</p>
                <pre v-if="sc.detailJson && sc.detailJson !== '{}'" class="code-block mono score-detail">{{ prettyJson(sc.detailJson) }}</pre>
              </div>
            </div>
          </section>

          <section v-else-if="drawerTab === 'trace'" class="drawer-section">
            <p v-if="traceLoading" class="cell-muted">正在加载 OTel Trace 链路…</p>
            <div v-else-if="traceError" class="error-banner" role="alert">{{ traceError }}</div>
            <TraceWaterfall v-else-if="traceDetail" :trace="traceDetail" :compact="true" />
          </section>

          <section v-else class="drawer-section">
            <h3>EvalAttempt 执行尝试时间线（{{ attempts.length }} 次）</h3>
            <p v-if="attemptsLoading" class="cell-muted">正在加载尝试记录…</p>
            <div v-else-if="attemptsError" class="error-banner" role="alert">{{ attemptsError }}</div>
            <p v-else-if="attempts.length === 0" class="cell-muted">尚无执行尝试记录（用例处于待执行或已跳过）。</p>
            <div v-else class="attempt-list">
              <div v-for="att in attempts" :key="att.id" class="attempt-card">
                <div class="attempt-head">
                  <span class="mono attempt-no">Attempt #{{ att.attemptNo }}</span>
                  <span :class="statusTagClass(attemptStatusMeta(att.status).tone)">
                    <TdIcon :name="attemptStatusMeta(att.status).icon" :size="11" />
                    <span>{{ attemptStatusMeta(att.status).label }}</span>
                  </span>
                  <span class="mono attempt-latency">{{ formatLatency(att.latencyMs) }}</span>
                </div>
                <div class="attempt-meta mono">
                  <span>Tokens: {{ att.inputTokens }} / {{ att.outputTokens }}</span>
                  <span>费用: {{ formatCostUsd(att.estimatedCostUsd) }}</span>
                  <span>{{ formatDateTime(att.startedAt) }} → {{ formatDateTime(att.finishedAt) }}</span>
                </div>
                <div v-if="att.errorType" class="attempt-err mono">
                  {{ att.errorType }}: {{ att.errorMessage }}
                </div>
              </div>
            </div>
          </section>
        </div>
      </el-drawer>

      <!-- L2 Offline Rescore Dialog -->
      <el-dialog v-model="rescoreDialogVisible" title="发起 L2 离线重评（零目标 API 费用）" width="540px">
        <el-form label-position="top">
          <el-form-item label="新重评任务名称">
            <el-input v-model="rescoreForm.name" />
          </el-form-item>
          <el-form-item label="启用规则断言重评">
            <el-switch v-model="rescoreForm.ruleEvalEnabled" />
          </el-form-item>
          <el-form-item label="启用 LLM-as-a-Judge 裁判重评">
            <el-switch v-model="rescoreForm.llmJudgeEnabled" />
          </el-form-item>
          <template v-if="rescoreForm.llmJudgeEnabled">
            <el-form-item label="裁判模型渠道" required>
              <el-select v-model="rescoreForm.judgeProviderId" style="width: 100%">
                <el-option
                  v-for="p in store.providers"
                  :key="p.id"
                  :label="`${p.name} (${p.providerType === 'MOCK' ? 'Mock' : p.defaultModel})`"
                  :value="p.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="通过门槛（1–5 整数分，默认 ≥ 4/5）">
              <el-input-number v-model="rescoreForm.judgePassMinRawScore" :min="1" :max="5" style="width: 100%" />
            </el-form-item>
            <el-form-item label="自定义评分标准（可选）">
              <el-input v-model="rescoreForm.judgePromptTemplate" type="textarea" :rows="2" />
            </el-form-item>
          </template>
        </el-form>
        <template #footer>
          <button type="button" class="btn btn--secondary" @click="rescoreDialogVisible = false">取消</button>
          <button type="button" class="btn btn--primary" :disabled="rescoring" @click="handleRescoreSubmit">
            {{ rescoring ? '启动中…' : '启动 L2 重评' }}
          </button>
        </template>
      </el-dialog>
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

.progress-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.progress-label {
  font-size: 13.5px;
  color: var(--td-text-primary);
}

.progress-meta {
  font-size: 12px;
  color: var(--td-text-secondary);
}

.progress-track {
  height: 8px;
  border-radius: var(--radius-pill);
  background-color: var(--td-bg-subtle);
  border: 1px solid var(--td-border);
  overflow: hidden;
  margin-bottom: 16px;
}

.progress-fill {
  height: 100%;
  background-color: var(--td-primary-bg);
  transition: width var(--dur-base) var(--ease);
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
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
  font-size: 15px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.metric-sub {
  font-size: 11.5px;
  font-weight: 400;
  color: var(--td-text-secondary);
}

.snapshot-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.snapshot-summary {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
}

.snapshot-meta {
  font-size: 12.5px;
  color: var(--td-text-secondary);
}

.snapshot-body {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid var(--td-border);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.snapshot-kv-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 8px 16px;
  font-size: 12.5px;
}

.kv-k {
  color: var(--td-text-secondary);
}

.code-block {
  margin: 0;
  padding: 12px;
  border-radius: var(--radius-sm);
  background-color: var(--td-bg-code);
  border: 1px solid var(--td-border);
  font-size: 12.5px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 300px;
  overflow: auto;
}

.case-key-cell {
  font-weight: 600;
}

.cell-sub {
  font-size: 12px;
  color: var(--td-text-secondary);
  margin-top: 2px;
}

.cell-muted {
  color: var(--td-text-secondary);
  font-size: 13px;
}

.output-preview,
.error-preview {
  max-width: 340px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
}

.error-preview {
  color: var(--td-danger-text);
}

.drawer-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.drawer-meta-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.drawer-section h3 {
  margin: 0 0 8px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.attempt-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.attempt-card {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.attempt-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.attempt-no {
  font-weight: 600;
  font-size: 13px;
}

.attempt-latency {
  margin-left: auto;
  font-size: 12px;
  color: var(--td-text-secondary);
}

.attempt-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--td-text-secondary);
}

.attempt-err {
  font-size: 12px;
  color: var(--td-danger-text);
  word-break: break-word;
}

.breakdown-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.section-sub-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.breakdown-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 10px;
}

.breakdown-item {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.breakdown-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.breakdown-rate {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.breakdown-bar-track {
  height: 5px;
  border-radius: var(--radius-pill);
  background-color: var(--td-border);
  overflow: hidden;
}

.breakdown-bar-fill {
  height: 100%;
  background-color: var(--td-primary-bg);
}

.breakdown-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  color: var(--td-text-secondary);
}

.score-reason {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--td-text-primary);
  word-break: break-word;
}

.score-detail {
  max-height: 140px;
  font-size: 11.5px;
}
</style>
