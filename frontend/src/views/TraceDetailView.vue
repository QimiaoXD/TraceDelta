<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getTraceByIdApi, type TraceDetail } from '../api/trace'
import TdIcon from '../components/TdIcon.vue'
import TraceWaterfall from '../components/TraceWaterfall.vue'
import { copyText } from '../utils/format'
import { formatLatency } from '../utils/runFormat'
import { extractTraceTimingBreakdown, isSafeInternalReturnPath } from '../utils/traceTiming'

const route = useRoute()
const router = useRouter()

const traceId = computed(() => String(route.params.traceId || ''))
const trace = ref<TraceDetail | null>(null)
const loading = ref(false)
const loadError = ref('')
const liveAnnouncement = ref('')

const safeReturnTo = computed(() => isSafeInternalReturnPath(route.query.returnTo))
const fromDiffId = computed(() => {
  const raw = route.query.fromDiff
  return typeof raw === 'string' && /^\d+$/.test(raw) ? raw : null
})
const fromCaseKey = computed(() =>
  typeof route.query.fromCase === 'string' && route.query.fromCase.trim()
    ? route.query.fromCase.trim()
    : null,
)
const sideLabel = computed(() => {
  if (route.query.side === 'candidate') return '候选 Trace'
  if (route.query.side === 'base') return '基准 Trace'
  return null
})
const focusKind = computed(() =>
  typeof route.query.focusKind === 'string' && route.query.focusKind.trim()
    ? route.query.focusKind.trim()
    : null,
)

const isFromDiff = computed(() => Boolean(safeReturnTo.value && safeReturnTo.value.startsWith('/diffs/')))

const timing = computed(() => extractTraceTimingBreakdown(trace.value))

function handleBack() {
  if (safeReturnTo.value) {
    router.push(safeReturnTo.value)
    return
  }
  if (trace.value?.runId) {
    router.push(`/runs/${trace.value.runId}`)
    return
  }
  router.back()
}

async function loadTrace() {
  if (!traceId.value) return
  loading.value = true
  loadError.value = ''
  try {
    trace.value = await getTraceByIdApi(traceId.value)
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载 Trace 链路失败'
  } finally {
    loading.value = false
  }
}

async function copyTraceId() {
  if (!trace.value?.traceId) return
  await copyText(trace.value.traceId, '已复制 traceId')
  liveAnnouncement.value = '已复制完整 traceId'
}

watch(traceId, loadTrace)
onMounted(loadTrace)
</script>

<template>
  <div class="view-stack">
    <div class="sr-only" aria-live="polite">{{ liveAnnouncement }}</div>

    <header class="view-header">
      <div class="view-title-group">
        <button
          v-if="safeReturnTo || trace?.runId"
          type="button"
          class="btn btn--secondary btn--sm"
          @click="handleBack"
        >
          <TdIcon name="arrow-left" :size="13" />
          <span>{{ isFromDiff ? '返回回归诊断' : '返回评测看板' }}</span>
        </button>
        <h1 class="view-title">Trace 链路回放</h1>
        <span v-if="sideLabel" class="micro-badge mono">{{ sideLabel }}</span>
        <span v-if="fromDiffId" class="micro-badge mono">
          Diff #{{ fromDiffId }}<template v-if="fromCaseKey"> · {{ fromCaseKey }}</template>
        </span>
        <button
          v-if="trace?.traceId"
          type="button"
          class="code-pill code-pill--copy"
          title="复制完整 traceId"
          @click="copyTraceId"
        >
          <TdIcon name="copy" :size="12" class="code-pill-icon" />
          <span class="code-pill-text">{{ trace.traceId }}</span>
        </button>
      </div>

      <div class="view-actions">
        <router-link
          v-if="isFromDiff && trace?.runId"
          :to="`/runs/${trace.runId}`"
          class="btn btn--secondary btn--sm"
        >
          <span>查看所属看板 #{{ trace.runId }}</span>
        </router-link>
        <button type="button" class="btn btn--secondary" :disabled="loading" @click="loadTrace">
          <TdIcon name="refresh" :size="14" />
          <span>刷新</span>
        </button>
      </div>
    </header>

    <div v-if="loadError" class="error-banner" role="alert">
      <span class="error-banner-body">
        <TdIcon name="alert-circle" :size="15" />
        <span>{{ loadError }}</span>
      </span>
      <button type="button" class="btn btn--secondary btn--sm" @click="loadTrace">
        <TdIcon name="refresh" :size="13" />
        <span>重试</span>
      </button>
    </div>

    <template v-else-if="trace">
      <section class="summary-strip mono" aria-label="Trace 耗时与归属摘要">
        <div class="summary-item">
          <span class="summary-k">case_key</span>
          <strong>{{ trace.caseKey || '—' }}</strong>
          <span class="summary-sub">Span 总数 {{ trace.spans.length }}</span>
        </div>
        <div class="summary-item">
          <span class="summary-k">目标调用耗时</span>
          <strong>{{ formatLatency(timing.targetLatencyMs) }}</strong>
          <span class="summary-sub">
            {{ timing.targetSpanKind || 'LLM/HTTP' }} · 性能退化判定口径
          </span>
        </div>
        <div class="summary-item">
          <span class="summary-k">评分阶段耗时</span>
          <strong>{{ formatLatency(timing.evaluatorLatencyMs) }}</strong>
          <span class="summary-sub">
            EVALUATOR（{{ timing.evaluatorSpanCount }} 个 Span，不计入性能退化）
          </span>
        </div>
        <div class="summary-item">
          <span class="summary-k">端到端总耗时</span>
          <strong>{{ formatLatency(trace.totalDurationMs) }}</strong>
          <span class="summary-sub">全链路含渲染、检索、调用与评分</span>
        </div>
        <div class="summary-item">
          <span class="summary-k">所属任务</span>
          <router-link v-if="trace.runId" :to="`/runs/${trace.runId}`" class="table-row-link">
            Run #{{ trace.runId }}
          </router-link>
          <strong v-else>—</strong>
          <span v-if="isFromDiff" class="summary-sub">返回将保留原 Diff 筛选与诊断抽屉</span>
        </div>
      </section>

      <TraceWaterfall :trace="trace" :preferred-span-kind="focusKind" />
    </template>
  </div>
</template>

<style scoped>
.summary-strip {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--radius-md);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-surface);
}

.summary-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.summary-k {
  font-size: 11.5px;
  color: var(--td-text-secondary);
}

.summary-item strong {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--td-text-primary);
}

.summary-sub {
  font-family: var(--font-sans);
  font-size: 11.5px;
  color: var(--td-text-secondary);
  line-height: 1.4;
}

@media (max-width: 1080px) {
  .summary-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .summary-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 480px) {
  .summary-strip {
    grid-template-columns: 1fr;
  }
}
</style>
