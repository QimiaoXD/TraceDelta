<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createGateRuleApi,
  deleteGateRuleApi,
  DIFF_GATE_METRICS,
  listGateResultsApi,
  RUN_GATE_METRICS,
  updateGateRuleApi,
  type GateCondition,
  type GateMetric,
  type GateOperator,
  type GateResultView,
  type GateRuleView,
  type GateScope,
} from '../api/gate'
import { useConsoleDataStore } from '../stores/consoleData'
import TdIcon from '../components/TdIcon.vue'
import { formatDateTime } from '../utils/format'
import { gateStatusMeta, statusTagClass } from '../utils/runFormat'

const router = useRouter()
const store = useConsoleDataStore()

const activeTab = ref<'rules' | 'results'>('rules')
const scopeFilter = ref<'ALL' | GateScope>('ALL')
const results = ref<GateResultView[]>([])
const loading = ref(false)
const loadError = ref('')

const dialogVisible = ref(false)
const editingRuleId = ref<number | null>(null)
const submitting = ref(false)
const formError = ref('')

const form = reactive({
  name: '',
  description: '',
  scope: 'RUN' as GateScope,
  enabled: true,
  conditions: [] as GateCondition[],
})

const selectedResult = ref<GateResultView | null>(null)
const resultDrawerVisible = ref(false)

const metricOptions = computed(() =>
  form.scope === 'RUN' ? RUN_GATE_METRICS : DIFF_GATE_METRICS,
)

const filteredRules = computed(() => {
  if (scopeFilter.value === 'ALL') return store.gateRules
  return store.gateRules.filter((r) => r.scope === scopeFilter.value)
})

const filteredResults = computed(() => {
  if (scopeFilter.value === 'ALL') return results.value
  return results.value.filter((r) => r.scope === scopeFilter.value)
})

function metricLabel(metric: GateMetric): string {
  const found = [...RUN_GATE_METRICS, ...DIFF_GATE_METRICS].find((m) => m.metric === metric)
  return found ? found.label : metric
}

function operatorSymbol(op: GateOperator): string {
  return op === 'GTE' ? '≥' : '≤'
}

function onScopeChange() {
  const first = metricOptions.value[0]
  form.conditions = [
    {
      metric: first.metric,
      operator: first.defaultOp,
      threshold: first.defaultThreshold,
    },
  ]
}

function addConditionRow() {
  const used = new Set(form.conditions.map((c) => c.metric))
  const next = metricOptions.value.find((m) => !used.has(m.metric)) ?? metricOptions.value[0]
  form.conditions.push({
    metric: next.metric,
    operator: next.defaultOp,
    threshold: next.defaultThreshold,
  })
}

function removeConditionRow(idx: number) {
  if (form.conditions.length <= 1) return
  form.conditions.splice(idx, 1)
}

function onMetricChange(cond: GateCondition) {
  const meta = metricOptions.value.find((m) => m.metric === cond.metric)
  if (meta) {
    cond.operator = meta.defaultOp
    cond.threshold = meta.defaultThreshold
  }
}

function openCreateDialog() {
  editingRuleId.value = null
  formError.value = ''
  form.name = ''
  form.description = ''
  form.scope = 'RUN'
  form.enabled = true
  form.conditions = [
    { metric: 'PASS_RATE', operator: 'GTE', threshold: 0.85 },
    { metric: 'EXEC_FAILURE_RATE', operator: 'LTE', threshold: 0.05 },
  ]
  dialogVisible.value = true
}

function openEditDialog(rule: GateRuleView) {
  editingRuleId.value = rule.id
  formError.value = ''
  form.name = rule.name
  form.description = rule.description ?? ''
  form.scope = rule.scope
  form.enabled = rule.enabled
  form.conditions = rule.conditions.map((c) => ({ ...c }))
  dialogVisible.value = true
}

async function handleSaveRule() {
  if (submitting.value) return
  formError.value = ''
  if (!form.name.trim()) {
    formError.value = '请输入门禁规则名称'
    return
  }
  if (form.conditions.length === 0) {
    formError.value = '至少需要一条门禁判定条件'
    return
  }
  submitting.value = true
  try {
    const payload = {
      name: form.name.trim(),
      description: form.description.trim() || null,
      scope: form.scope,
      enabled: form.enabled,
      conditions: form.conditions.map((c) => ({
        metric: c.metric,
        operator: c.operator,
        threshold: Number(c.threshold),
      })),
    }
    if (editingRuleId.value) {
      await updateGateRuleApi(editingRuleId.value, payload)
      ElMessage.success('门禁规则已更新（历史判定快照不受影响）')
    } else {
      await createGateRuleApi(payload)
      ElMessage.success('门禁规则已创建')
    }
    dialogVisible.value = false
    await refresh()
  } catch (err) {
    formError.value = err instanceof Error ? err.message : '保存门禁规则失败'
  } finally {
    submitting.value = false
  }
}

async function handleDeleteRule(rule: GateRuleView) {
  try {
    await ElMessageBox.confirm(
      `确认删除门禁规则「${rule.name}」？已生成的历史判定记录仍将保留当时的规则快照。`,
      '删除门禁规则',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  await deleteGateRuleApi(rule.id)
  ElMessage.success('门禁规则已删除')
  await refresh()
}

function openResultDrawer(res: GateResultView) {
  selectedResult.value = res
  resultDrawerVisible.value = true
}

function jumpToTarget(res: GateResultView) {
  if (res.scope === 'RUN') {
    router.push(`/runs/${res.targetId}`)
  } else {
    router.push(`/diffs/${res.targetId}`)
  }
}

async function refresh() {
  loading.value = true
  loadError.value = ''
  try {
    const [, resList] = await Promise.all([store.fetchGateRules(), listGateResultsApi()])
    results.value = resList
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载质量门禁数据失败'
  } finally {
    loading.value = false
  }
}

onMounted(refresh)
</script>

<template>
  <div class="view-stack">
    <div class="page-header">
      <div>
        <h1 class="page-title">质量门禁</h1>
        <p class="page-subtitle">
          配置 Run 级与 Diff 级发布准入规则，持久化每次 PASSED / BLOCKED 判定与触发明细（指标缺失默认 Fail-Closed 拦截）
        </p>
      </div>
      <div class="header-actions">
        <button type="button" class="btn btn--secondary" @click="refresh">
          <TdIcon name="refresh" :size="14" />
          <span>刷新</span>
        </button>
        <button type="button" class="btn btn--primary" @click="openCreateDialog">
          <TdIcon name="plus" :size="14" />
          <span>新建门禁规则</span>
        </button>
      </div>
    </div>

    <div v-if="loadError" class="error-banner" role="alert">
      <TdIcon name="alert-circle" :size="16" />
      <span>{{ loadError }}</span>
      <button type="button" class="btn btn--secondary btn--sm" @click="refresh">重试</button>
    </div>

    <div class="toolbar-row">
      <div class="seg-group" role="tablist">
        <button
          type="button"
          class="seg-btn"
          :class="{ 'is-active': activeTab === 'rules' }"
          @click="activeTab = 'rules'"
        >
          门禁规则 ({{ store.gateRules.length }})
        </button>
        <button
          type="button"
          class="seg-btn"
          :class="{ 'is-active': activeTab === 'results' }"
          @click="activeTab = 'results'"
        >
          判定记录 ({{ results.length }})
        </button>
      </div>

      <div class="seg-group">
        <button
          v-for="s in (['ALL', 'RUN', 'DIFF'] as const)"
          :key="s"
          type="button"
          class="seg-btn"
          :class="{ 'is-active': scopeFilter === s }"
          @click="scopeFilter = s"
        >
          {{ s === 'ALL' ? '全部作用域' : s === 'RUN' ? 'Run 级' : 'Diff 级' }}
        </button>
      </div>
    </div>

    <section v-if="activeTab === 'rules'" class="surface-panel">
      <div v-if="!loading && filteredRules.length === 0" class="empty-state">
        <TdIcon name="shield-check" :size="28" />
        <p class="empty-title">暂无质量门禁规则</p>
        <p class="empty-desc">创建 Run 级（如通过率 ≥ 85%、P95 ≤ 2000ms）或 Diff 级（功能退化 ≤ 0）规则，在评测与回归报告中一键判定放行。</p>
        <button type="button" class="btn btn--primary" @click="openCreateDialog">新建门禁规则</button>
      </div>

      <div v-else class="table-scroll">
        <table class="td-table">
          <thead>
            <tr>
              <th>规则名称</th>
              <th>作用域</th>
              <th>判定条件（全部满足放行）</th>
              <th>更新时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="rule in filteredRules" :key="rule.id">
              <td>
                <div class="cell-primary">{{ rule.name }}</div>
                <div v-if="rule.description" class="cell-secondary">{{ rule.description }}</div>
              </td>
              <td>
                <span class="mono-pill">{{ rule.scope }}</span>
              </td>
              <td>
                <div class="cond-list">
                  <span v-for="(c, idx) in rule.conditions" :key="idx" class="cond-chip mono">
                    {{ metricLabel(c.metric) }} {{ operatorSymbol(c.operator) }} {{ c.threshold }}
                  </span>
                </div>
              </td>
              <td class="mono muted">{{ formatDateTime(rule.updatedAt) }}</td>
              <td class="col-actions">
                <button type="button" class="btn btn--ghost btn--sm" @click="openEditDialog(rule)">编辑</button>
                <button type="button" class="btn btn--ghost btn--sm danger-text" @click="handleDeleteRule(rule)">删除</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section v-else class="surface-panel">
      <div v-if="!loading && filteredResults.length === 0" class="empty-state">
        <TdIcon name="shield-check" :size="28" />
        <p class="empty-title">暂无门禁判定记录</p>
        <p class="empty-desc">在「评测任务详情」或「回归对比详情」页点击执行门禁，即可持久化留档判定结果。</p>
      </div>

      <div v-else class="table-scroll">
        <table class="td-table">
          <thead>
            <tr>
              <th>判定结论</th>
              <th>规则快照</th>
              <th>目标对象</th>
              <th>检查项</th>
              <th>判定时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="res in filteredResults" :key="res.id">
              <td>
                <span :class="statusTagClass(gateStatusMeta(res.status).tone)">
                  <TdIcon :name="gateStatusMeta(res.status).icon" :size="13" />
                  <span>{{ gateStatusMeta(res.status).label }}</span>
                </span>
              </td>
              <td>
                <div class="cell-primary">{{ res.gateRuleNameSnapshot }}</div>
                <span class="mono-pill">{{ res.scope }}</span>
              </td>
              <td>
                <button type="button" class="link-btn" @click="jumpToTarget(res)">
                  {{ res.targetNameSnapshot }}
                </button>
                <div class="mono cell-secondary">#{{ res.targetId }}</div>
              </td>
              <td class="mono">
                {{ res.passedChecks }} / {{ res.totalChecks }} 通过
              </td>
              <td class="mono muted">{{ formatDateTime(res.evaluatedAt) }}</td>
              <td class="col-actions">
                <button type="button" class="btn btn--secondary btn--sm" @click="openResultDrawer(res)">
                  触发明细
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- Create / Edit Rule Dialog -->
    <el-dialog
      v-model="dialogVisible"
      :title="editingRuleId ? '编辑质量门禁规则' : '新建质量门禁规则'"
      width="640px"
      destroy-on-close
    >
      <div v-if="formError" class="error-banner" role="alert" style="margin-bottom: 12px">
        <TdIcon name="alert-circle" :size="16" />
        <span>{{ formError }}</span>
      </div>

      <div class="form-grid">
        <label class="field-block">
          <span class="field-label">规则名称 *</span>
          <input v-model="form.name" class="td-input" placeholder="例如：上线前 Run 基线门禁" />
        </label>

        <label class="field-block">
          <span class="field-label">作用域 *</span>
          <select v-model="form.scope" class="td-input" :disabled="editingRuleId !== null" @change="onScopeChange">
            <option value="RUN">RUN（单次评测任务级）</option>
            <option value="DIFF">DIFF（五维回归对比级）</option>
          </select>
        </label>

        <label class="field-block field-full">
          <span class="field-label">规则说明</span>
          <input v-model="form.description" class="td-input" placeholder="可选，说明门禁适用场景" />
        </label>
      </div>

      <div class="cond-editor">
        <div class="cond-editor-head">
          <span class="field-label">门禁条件（AND：全部满足才放行）</span>
          <button type="button" class="btn btn--secondary btn--sm" @click="addConditionRow">
            <TdIcon name="plus" :size="13" />
            <span>添加条件</span>
          </button>
        </div>

        <div v-for="(cond, idx) in form.conditions" :key="idx" class="cond-row">
          <select v-model="cond.metric" class="td-input" @change="onMetricChange(cond)">
            <option v-for="m in metricOptions" :key="m.metric" :value="m.metric">{{ m.label }}</option>
          </select>
          <select v-model="cond.operator" class="td-input op-select">
            <option value="GTE">≥ (GTE)</option>
            <option value="LTE">≤ (LTE)</option>
          </select>
          <input v-model.number="cond.threshold" type="number" step="any" class="td-input mono threshold-input" />
          <button
            type="button"
            class="btn btn--ghost btn--sm"
            :disabled="form.conditions.length <= 1"
            @click="removeConditionRow(idx)"
          >
            <TdIcon name="x" :size="14" />
          </button>
        </div>
      </div>

      <template #footer>
        <button type="button" class="btn btn--secondary" @click="dialogVisible = false">取消</button>
        <button type="button" class="btn btn--primary" :disabled="submitting" @click="handleSaveRule">
          {{ submitting ? '保存中…' : '保存规则' }}
        </button>
      </template>
    </el-dialog>

    <!-- Gate Result Trigger Drawer -->
    <el-drawer v-model="resultDrawerVisible" title="质量门禁判定明细" size="520px">
      <template v-if="selectedResult">
        <div class="drawer-head-meta">
          <span :class="statusTagClass(gateStatusMeta(selectedResult.status).tone)">
            <TdIcon :name="gateStatusMeta(selectedResult.status).icon" :size="14" />
            <span>{{ gateStatusMeta(selectedResult.status).label }}</span>
          </span>
          <span class="mono muted">{{ formatDateTime(selectedResult.evaluatedAt) }}</span>
        </div>
        <p class="drawer-title">{{ selectedResult.gateRuleNameSnapshot }}</p>
        <p class="drawer-sub">
          目标：<button type="button" class="link-btn" @click="jumpToTarget(selectedResult)">{{ selectedResult.targetNameSnapshot }} (#{{ selectedResult.targetId }})</button>
        </p>

        <div class="trigger-list">
          <div v-for="(t, i) in selectedResult.triggers" :key="i" class="trigger-card">
            <div class="trigger-top">
              <span class="trigger-metric">{{ metricLabel(t.metric) }}</span>
              <span :class="statusTagClass(t.passed ? 'success' : 'danger')">
                <TdIcon :name="t.passed ? 'check-circle' : 'alert-circle'" :size="12" />
                <span>{{ t.passed ? '通过' : '拦截' }}</span>
              </span>
            </div>
            <div class="trigger-vals mono">
              实际值：<strong>{{ t.actualValue === null ? '缺失' : t.actualValue }}</strong>
              · 要求：{{ operatorSymbol(t.operator) }} {{ t.threshold }}
            </div>
            <p class="trigger-msg">{{ t.message }}</p>
          </div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.view-stack { display: flex; flex-direction: column; gap: 16px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.page-title { font-size: 22px; font-weight: 600; margin: 0; color: var(--td-text-primary); }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: var(--td-text-secondary); }
.header-actions { display: flex; gap: 8px; }
.toolbar-row { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.seg-group { display: inline-flex; background: var(--td-bg-subtle); border: 1px solid var(--td-border); border-radius: 6px; padding: 2px; gap: 2px; }
.seg-btn { border: none; background: transparent; color: var(--td-text-secondary); padding: 6px 12px; font-size: 13px; border-radius: 4px; cursor: pointer; }
.seg-btn.is-active { background: var(--td-bg-surface); color: var(--td-text-primary); font-weight: 500; border: 1px solid var(--td-border); }
.surface-panel { background: var(--td-bg-surface); border: 1px solid var(--td-border); border-radius: 8px; overflow: hidden; }
.table-scroll { overflow-x: auto; }
.td-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.td-table th { text-align: left; padding: 10px 14px; font-size: 12px; color: var(--td-text-secondary); background: var(--td-bg-subtle); border-bottom: 1px solid var(--td-border); font-weight: 500; }
.td-table td { padding: 12px 14px; border-bottom: 1px solid var(--td-border); vertical-align: middle; color: var(--td-text-primary); }
.td-table tr:last-child td { border-bottom: none; }
.col-actions { text-align: right; white-space: nowrap; }
.cell-primary { font-weight: 500; color: var(--td-text-primary); }
.cell-secondary { font-size: 12px; color: var(--td-text-muted); margin-top: 2px; }
.mono { font-family: var(--td-font-mono); font-variant-numeric: tabular-nums; }
.muted { color: var(--td-text-secondary); }
.mono-pill { display: inline-block; padding: 2px 6px; border-radius: 4px; font-size: 11px; font-family: var(--td-font-mono); background: var(--td-bg-subtle); border: 1px solid var(--td-border); color: var(--td-text-secondary); }
.cond-list { display: flex; flex-wrap: wrap; gap: 6px; }
.cond-chip { padding: 2px 8px; font-size: 12px; border-radius: 4px; background: var(--td-bg-subtle); border: 1px solid var(--td-border); color: var(--td-text-primary); }
.link-btn { border: none; background: transparent; padding: 0; color: var(--td-text-primary); text-decoration: underline; cursor: pointer; font-size: 13px; font-weight: 500; }
.danger-text { color: var(--td-danger-text, #be123c); }
.empty-state { padding: 48px 24px; text-align: center; color: var(--td-text-secondary); display: flex; flex-direction: column; align-items: center; gap: 8px; }
.empty-title { font-size: 15px; font-weight: 600; color: var(--td-text-primary); margin: 4px 0 0; }
.empty-desc { max-width: 480px; font-size: 13px; margin: 0 0 8px; }
.form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.field-block { display: flex; flex-direction: column; gap: 6px; }
.field-full { grid-column: 1 / -1; }
.field-label { font-size: 12px; font-weight: 500; color: var(--td-text-secondary); }
.td-input { width: 100%; height: 34px; padding: 0 10px; border-radius: 6px; border: 1px solid var(--td-border-strong); background: var(--td-bg-surface); color: var(--td-text-primary); font-size: 13px; outline: none; box-sizing: border-box; }
.td-input:focus { border-color: var(--td-focus); box-shadow: 0 0 0 2px color-mix(in srgb, var(--td-focus) 18%, transparent); }
.cond-editor { margin-top: 16px; display: flex; flex-direction: column; gap: 8px; }
.cond-editor-head { display: flex; justify-content: space-between; align-items: center; }
.cond-row { display: grid; grid-template-columns: 1fr 110px 120px 32px; gap: 8px; align-items: center; }
.drawer-head-meta { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; }
.drawer-title { font-size: 16px; font-weight: 600; margin: 0 0 4px; }
.drawer-sub { font-size: 13px; color: var(--td-text-secondary); margin: 0 0 16px; }
.trigger-list { display: flex; flex-direction: column; gap: 10px; }
.trigger-card { border: 1px solid var(--td-border); border-radius: 8px; padding: 12px; background: var(--td-bg-subtle); }
.trigger-top { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
.trigger-metric { font-weight: 600; font-size: 13px; }
.trigger-vals { font-size: 12px; color: var(--td-text-secondary); margin-bottom: 4px; }
.trigger-msg { margin: 0; font-size: 13px; color: var(--td-text-primary); }
</style>
