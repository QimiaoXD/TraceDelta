<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createDiffApi,
  deleteDiffApi,
  type CreateDiffPayload,
  type DiffReportSummary,
} from '../api/diff'
import { isActiveRunStatus } from '../api/run'
import { useConsoleDataStore } from '../stores/consoleData'
import TdIcon from '../components/TdIcon.vue'
import { formatDateTime } from '../utils/format'
import {
  formatPercent,
  formatPercentDelta,
  formatQualityScore,
  formatScoreDelta,
} from '../utils/runFormat'

const route = useRoute()
const router = useRouter()
const store = useConsoleDataStore()

const diffs = computed(() => store.diffs)
const terminalRuns = computed(() => store.runs.filter((r) => !isActiveRunStatus(r.status)))
const diffGateRules = computed(() => store.gateRules.filter((r) => r.scope === 'DIFF'))

const keyword = ref('')
const loadError = ref('')
const liveAnnouncement = ref('')

const dialogVisible = ref(false)
const submitting = ref(false)
const formError = ref('')
const showThresholds = ref(false)
const formAlertRef = ref<HTMLElement | null>(null)

const form = reactive({
  name: '',
  baseRunId: null as number | null,
  candidateRunId: null as number | null,
  qualityDropThreshold: 0.2,
  latencyRatioThreshold: 1.5,
  latencyMinDeltaMs: 100,
  tokenRatioThreshold: 1.3,
  tokenMinDelta: 20,
  costRatioThreshold: 1.3,
  costMinDeltaUsd: 0.0001,
  gateRuleId: null as number | null,
})

const filteredDiffs = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  if (!q) return diffs.value
  return diffs.value.filter(
    (d) =>
      d.name.toLowerCase().includes(q) ||
      d.baseRunNameSnapshot.toLowerCase().includes(q) ||
      d.candidateRunNameSnapshot.toLowerCase().includes(q) ||
      String(d.id).includes(q),
  )
})

function totalRegressionCount(d: DiffReportSummary): number {
  return (
    d.functionalRegressions +
    d.qualityRegressions +
    d.performanceRegressions +
    d.costRegressions +
    d.reliabilityRegressions
  )
}

async function refresh() {
  loadError.value = ''
  try {
    await Promise.all([store.fetchDiffs(), store.fetchRuns()])
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载回归对比报告失败'
  }
}

async function openCreateDialog(prefillBaseRunId?: number) {
  formError.value = ''
  showThresholds.value = false
  form.name = ''
  form.baseRunId = prefillBaseRunId ?? null
  form.candidateRunId = null
  form.qualityDropThreshold = 0.2
  form.latencyRatioThreshold = 1.5
  form.latencyMinDeltaMs = 100
  form.tokenRatioThreshold = 1.3
  form.tokenMinDelta = 20
  form.costRatioThreshold = 1.3
  form.costMinDeltaUsd = 0.0001
  form.gateRuleId = null
  dialogVisible.value = true

  try {
    const [runs] = await Promise.all([store.fetchRuns(), store.fetchGateRules()])
    const finished = runs.filter((r) => !isActiveRunStatus(r.status))
    if (prefillBaseRunId && finished.some((r) => r.id === prefillBaseRunId)) {
      form.baseRunId = prefillBaseRunId
      const other = finished.find((r) => r.id !== prefillBaseRunId)
      form.candidateRunId = other ? other.id : null
    } else if (finished.length >= 2) {
      form.baseRunId = finished[1].id
      form.candidateRunId = finished[0].id
    } else if (finished.length === 1) {
      form.baseRunId = finished[0].id
    }
  } catch {
    formError.value = '加载已完成评测任务失败，请重试'
  }
}

async function handleCreate() {
  if (submitting.value) return
  formError.value = ''

  if (!form.baseRunId || !form.candidateRunId) {
    formError.value = '请选择基准（Base）与候选（Candidate）两次已结束的评测任务'
    await nextTick()
    formAlertRef.value?.focus()
    return
  }
  if (form.baseRunId === form.candidateRunId) {
    formError.value = '基准任务与候选任务不能相同'
    await nextTick()
    formAlertRef.value?.focus()
    return
  }

  const payload: CreateDiffPayload = {
    name: form.name.trim() || undefined,
    baseRunId: form.baseRunId,
    candidateRunId: form.candidateRunId,
    thresholds: {
      qualityDropThreshold: form.qualityDropThreshold,
      latencyRatioThreshold: form.latencyRatioThreshold,
      latencyMinDeltaMs: form.latencyMinDeltaMs,
      tokenRatioThreshold: form.tokenRatioThreshold,
      tokenMinDelta: form.tokenMinDelta,
      costRatioThreshold: form.costRatioThreshold,
      costMinDeltaUsd: form.costMinDeltaUsd,
    },
    gateRuleId: form.gateRuleId,
  }

  submitting.value = true
  try {
    const created = await createDiffApi(payload)
    store.rememberDiffName(created.id, created.name)
    dialogVisible.value = false
    ElMessage.success(`回归对比报告「${created.name}」已生成`)
    liveAnnouncement.value = `已生成回归对比报告 ${created.name}`
    router.push(`/diffs/${created.id}`)
  } catch (err) {
    formError.value = err instanceof Error ? err.message : '生成回归对比报告失败'
    await nextTick()
    formAlertRef.value?.focus()
  } finally {
    submitting.value = false
  }
}

async function handleDelete(d: DiffReportSummary) {
  try {
    await ElMessageBox.confirm(
      `确认删除回归对比报告「${d.name}」？不会删除其引用的原始评测任务。`,
      '删除回归对比报告',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  await deleteDiffApi(d.id)
  store.removeDiffCache(d.id)
  ElMessage.success(`已删除回归对比报告「${d.name}」`)
  liveAnnouncement.value = `已删除回归对比报告 ${d.name}`
}

onMounted(async () => {
  await refresh()
  const baseRunParam = Number(route.query.baseRunId)
  if (baseRunParam && !Number.isNaN(baseRunParam)) {
    openCreateDialog(baseRunParam)
  }
})
</script>

<template>
  <div class="view-stack">
    <div class="sr-only" aria-live="polite">{{ liveAnnouncement }}</div>

    <header class="view-header">
      <div class="view-title-group">
        <h1 class="view-title">回归对比</h1>
        <span class="micro-badge mono">五维 Regression Diff</span>
      </div>
      <div class="view-actions">
        <button type="button" class="btn btn--secondary" @click="refresh">
          <TdIcon name="refresh" :size="14" />
          <span>刷新</span>
        </button>
        <button type="button" class="btn btn--primary" @click="openCreateDialog()">
          <TdIcon name="git-compare" :size="14" />
          <span>新建回归对比</span>
        </button>
      </div>
    </header>

    <div class="view-toolbar">
      <div class="search-box">
        <TdIcon name="search" :size="14" class="search-box-icon" />
        <input
          v-model="keyword"
          type="search"
          class="search-box-input"
          placeholder="按报告名称、基准任务或候选任务搜索…"
          aria-label="搜索回归对比报告"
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

      <span v-if="store.diffsLoaded" class="view-count mono" aria-live="polite">
        {{ filteredDiffs.length }}<template v-if="keyword.trim()"> / {{ diffs.length }}</template> 份对比报告
      </span>
    </div>

    <div v-if="loadError" class="error-banner" role="alert">
      <span class="error-banner-body">
        <TdIcon name="alert-circle" :size="15" />
        <span>{{ loadError }}</span>
      </span>
      <button type="button" class="btn btn--secondary btn--sm" @click="refresh">
        <TdIcon name="refresh" :size="13" />
        <span>重试</span>
      </button>
    </div>

    <section v-else-if="store.diffsLoaded && diffs.length === 0" class="empty-panel">
      <div class="empty-panel-icon" aria-hidden="true">
        <TdIcon name="git-compare" :size="18" />
      </div>
      <h2>尚无回归对比报告</h2>
      <p>选择两次已结束的评测任务，自动进行功能、质量、性能、成本、可靠性五维回归对比与公平性校验。</p>
      <button type="button" class="btn btn--primary" @click="openCreateDialog()">
        <TdIcon name="git-compare" :size="14" />
        <span>新建回归对比</span>
      </button>
    </section>

    <section v-else-if="store.diffsLoaded && filteredDiffs.length === 0" class="empty-panel">
      <div class="empty-panel-icon" aria-hidden="true">
        <TdIcon name="search" :size="18" />
      </div>
      <h2>没有匹配的对比报告</h2>
      <p>尝试调整或清空搜索关键字。</p>
      <button type="button" class="btn btn--secondary" @click="keyword = ''">清除搜索</button>
    </section>

    <div v-else-if="store.diffsLoaded" class="data-table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th>报告与对比双方</th>
            <th class="col-num">对齐 / 公平性</th>
            <th>五维退化摘要</th>
            <th class="col-num">通过率 / 质量分变化</th>
            <th>创建时间</th>
            <th class="col-actions">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="d in filteredDiffs" :key="d.id">
            <td>
              <router-link :to="`/diffs/${d.id}`" class="table-row-link">
                <span class="table-row-link-text">{{ d.name }}</span>
              </router-link>
              <div class="table-subtext mono">
                基准 #{{ d.baseRunId }} {{ d.baseRunNameSnapshot }} → 候选 #{{ d.candidateRunId }} {{ d.candidateRunNameSnapshot }}
              </div>
            </td>
            <td class="col-num mono">
              <div>{{ d.alignedCases }} 对齐</div>
              <div v-if="d.unfairCases > 0" class="cell-warning">
                含 {{ d.unfairCases }} 条非公平
              </div>
              <div v-else class="cell-sub">全部公平</div>
            </td>
            <td>
              <div class="dim-pill-row mono">
                <span v-if="totalRegressionCount(d) === 0" class="status-tag status-tag--success">
                  <TdIcon name="check-circle" :size="11" />
                  <span>无退化</span>
                </span>
                <template v-else>
                  <span v-if="d.functionalRegressions > 0" class="status-tag status-tag--danger">
                    功能 -{{ d.functionalRegressions }}
                  </span>
                  <span v-if="d.qualityRegressions > 0" class="status-tag status-tag--danger">
                    质量 -{{ d.qualityRegressions }}
                  </span>
                  <span v-if="d.performanceRegressions > 0" class="status-tag status-tag--warning">
                    性能 -{{ d.performanceRegressions }}
                  </span>
                  <span v-if="d.costRegressions > 0" class="status-tag status-tag--warning">
                    成本 -{{ d.costRegressions }}
                  </span>
                  <span v-if="d.reliabilityRegressions > 0" class="status-tag status-tag--danger">
                    可靠 -{{ d.reliabilityRegressions }}
                  </span>
                </template>
              </div>
            </td>
            <td class="col-num mono">
              <div>
                {{ formatPercent(d.basePassRate) }} → {{ formatPercent(d.candidatePassRate) }}
                <span
                  v-if="d.passRateDelta !== null"
                  :class="d.passRateDelta < 0 ? 'delta-neg' : d.passRateDelta > 0 ? 'delta-pos' : 'cell-sub'"
                >
                  ({{ formatPercentDelta(d.passRateDelta) }})
                </span>
              </div>
              <div class="cell-sub">
                质量 {{ formatQualityScore(d.baseAvgQualityScore) }} → {{ formatQualityScore(d.candidateAvgQualityScore) }}
                <template v-if="d.avgQualityScoreDelta !== null">
                  ({{ formatScoreDelta(d.avgQualityScoreDelta) }})
                </template>
              </div>
            </td>
            <td class="mono cell-muted">{{ formatDateTime(d.createdAt) }}</td>
            <td class="col-actions">
              <div class="row-action-inline">
                <router-link :to="`/diffs/${d.id}`" class="btn btn--secondary btn--sm">
                  <span>查看报告</span>
                  <TdIcon name="chevron-right" :size="13" />
                </router-link>
                <button
                  type="button"
                  class="btn btn--icon"
                  :aria-label="`删除报告：${d.name}`"
                  title="删除报告"
                  @click="handleDelete(d)"
                >
                  <TdIcon name="trash" :size="14" />
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <el-dialog v-model="dialogVisible" title="新建五维回归对比" width="600px">
      <div
        v-if="formError"
        ref="formAlertRef"
        class="error-banner"
        role="alert"
        tabindex="-1"
        style="margin-bottom: 14px"
      >
        <span class="error-banner-body">
          <TdIcon name="alert-circle" :size="15" />
          <span>{{ formError }}</span>
        </span>
      </div>

      <el-form label-position="top" @submit.prevent="handleCreate">
        <el-form-item label="基准评测任务（Base Run，仅限终态任务）" required>
          <el-select v-model="form.baseRunId" placeholder="选择基准版本" style="width: 100%">
            <el-option
              v-for="r in terminalRuns"
              :key="r.id"
              :label="`#${r.id} ${r.name} (${r.datasetNameSnapshot} v${r.datasetVersionNo} · 通过率 ${formatPercent(r.passRate)})`"
              :value="r.id"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="候选评测任务（Candidate Run，仅限终态任务）" required>
          <el-select v-model="form.candidateRunId" placeholder="选择待验收候选版本" style="width: 100%">
            <el-option
              v-for="r in terminalRuns"
              :key="r.id"
              :label="`#${r.id} ${r.name} (${r.datasetNameSnapshot} v${r.datasetVersionNo} · 通过率 ${formatPercent(r.passRate)})`"
              :value="r.id"
              :disabled="r.id === form.baseRunId"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="报告名称（可选）">
          <el-input v-model="form.name" placeholder="留空自动生成：基准名 vs 候选名" />
        </el-form-item>

        <el-form-item v-if="diffGateRules.length > 0" label="对比完成后自动执行 Diff 级质量门禁（可选）">
          <el-select v-model="form.gateRuleId" clearable placeholder="不自动触发" style="width: 100%">
            <el-option
              v-for="g in diffGateRules"
              :key="g.id"
              :label="`${g.name}（${g.conditions.length} 条条件）`"
              :value="g.id"
            />
          </el-select>
        </el-form-item>

        <div class="advanced-toggle">
          <button
            type="button"
            class="btn btn--ghost btn--sm"
            :aria-expanded="showThresholds"
            @click="showThresholds = !showThresholds"
          >
            <TdIcon :name="showThresholds ? 'chevron-down' : 'chevron-right'" :size="13" />
            <span>五维回归阈值与防抖下限（可按需调整）</span>
          </button>
        </div>

        <div v-if="showThresholds" class="advanced-box">
          <div class="form-grid-2">
            <el-form-item label="单题质量分下降阈值 (0–1)">
              <el-input-number v-model="form.qualityDropThreshold" :min="0.05" :max="1" :step="0.05" :precision="2" style="width: 100%" />
            </el-form-item>
            <el-form-item label="延迟增幅倍数阈值 (≥1.0x)">
              <el-input-number v-model="form.latencyRatioThreshold" :min="1" :max="20" :step="0.1" :precision="2" style="width: 100%" />
            </el-form-item>
          </div>
          <div class="form-grid-2">
            <el-form-item label="延迟最小增量防抖 (ms)">
              <el-input-number v-model="form.latencyMinDeltaMs" :min="0" :max="60000" :step="20" style="width: 100%" />
            </el-form-item>
            <el-form-item label="Token 增幅倍数阈值 (≥1.0x)">
              <el-input-number v-model="form.tokenRatioThreshold" :min="1" :max="20" :step="0.1" :precision="2" style="width: 100%" />
            </el-form-item>
          </div>
          <div class="form-grid-3">
            <el-form-item label="Token 最小增量">
              <el-input-number v-model="form.tokenMinDelta" :min="0" :max="10000" :step="10" style="width: 100%" />
            </el-form-item>
            <el-form-item label="费用增幅倍数">
              <el-input-number v-model="form.costRatioThreshold" :min="1" :max="20" :step="0.1" :precision="2" style="width: 100%" />
            </el-form-item>
            <el-form-item label="费用最小增量 (USD)">
              <el-input-number v-model="form.costMinDeltaUsd" :min="0" :max="10" :step="0.0001" :precision="4" style="width: 100%" />
            </el-form-item>
          </div>
        </div>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--secondary" :disabled="submitting" @click="dialogVisible = false">
            取消
          </button>
          <button type="button" class="btn btn--primary" :disabled="submitting" @click="handleCreate">
            <TdIcon name="git-compare" :size="14" />
            <span>{{ submitting ? '计算对比中…' : '生成五维对比报告' }}</span>
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.cell-sub {
  font-size: 12px;
  color: var(--td-text-secondary);
  margin-top: 2px;
}

.cell-warning {
  font-size: 12px;
  color: var(--td-warning-text);
  margin-top: 2px;
}

.cell-muted {
  color: var(--td-text-secondary);
  white-space: nowrap;
}

.dim-pill-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.delta-neg {
  color: var(--td-danger-text);
}

.delta-pos {
  color: var(--td-success-text);
}

.row-action-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.advanced-toggle {
  margin-bottom: 10px;
}

.advanced-box {
  padding: 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--td-border);
  background-color: var(--td-bg-subtle);
}

.form-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.form-grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 640px) {
  .form-grid-2,
  .form-grid-3 {
    grid-template-columns: 1fr;
  }
}
</style>
