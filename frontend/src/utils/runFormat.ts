import type { IconName } from '../components/TdIcon.vue'
import type {
  EvalAttemptStatus,
  EvalResultStatus,
  EvalRunStatus,
  EvalScoreConclusion,
} from '../api/run'
import type { RegressionDimension } from '../api/diff'

export interface StatusMeta {
  label: string
  tone: 'neutral' | 'success' | 'warning' | 'danger'
  icon: IconName
}

export function runStatusMeta(status: EvalRunStatus): StatusMeta {
  switch (status) {
    case 'PENDING':
      return { label: '排队中', tone: 'neutral', icon: 'clock' }
    case 'RUNNING':
      return { label: '运行中', tone: 'warning', icon: 'activity' }
    case 'COMPLETED':
      return { label: '已完成', tone: 'success', icon: 'check-circle' }
    case 'PARTIAL_FAILED':
      return { label: '部分失败', tone: 'warning', icon: 'alert-triangle' }
    case 'FAILED':
      return { label: '已失败', tone: 'danger', icon: 'alert-circle' }
    case 'CANCELLED':
      return { label: '已取消', tone: 'neutral', icon: 'x' }
  }
}

export function resultStatusMeta(status: EvalResultStatus): StatusMeta {
  switch (status) {
    case 'PENDING':
      return { label: '待执行', tone: 'neutral', icon: 'clock' }
    case 'RUNNING':
      return { label: '执行中', tone: 'warning', icon: 'activity' }
    case 'EXEC_SUCCEEDED':
      return { label: '执行成功', tone: 'success', icon: 'check-circle' }
    case 'EXEC_FAILED':
      return { label: '执行失败', tone: 'danger', icon: 'alert-circle' }
    case 'SKIPPED':
      return { label: '已跳过', tone: 'warning', icon: 'alert-triangle' }
  }
}

export function scoreConclusionMeta(conclusion?: EvalScoreConclusion | string | null): StatusMeta {
  switch (conclusion) {
    case 'PASSED':
      return { label: '通过', tone: 'success', icon: 'check-circle' }
    case 'FAILED':
      return { label: '不通过', tone: 'danger', icon: 'alert-circle' }
    default:
      return { label: '未评分', tone: 'neutral', icon: 'info' }
  }
}

export function attemptStatusMeta(status: EvalAttemptStatus): StatusMeta {
  switch (status) {
    case 'RUNNING':
      return { label: '执行中', tone: 'warning', icon: 'activity' }
    case 'SUCCEEDED':
      return { label: '成功', tone: 'success', icon: 'check-circle' }
    case 'TIMEOUT':
      return { label: '超时', tone: 'danger', icon: 'clock' }
    case 'FAILED':
      return { label: '失败', tone: 'danger', icon: 'alert-circle' }
    case 'INTERRUPTED_UNKNOWN':
      return { label: '未知中断', tone: 'warning', icon: 'alert-triangle' }
  }
}

export function dimensionLabel(dim: RegressionDimension | string): string {
  switch (dim) {
    case 'FUNCTIONAL':
      return '功能退化'
    case 'QUALITY':
      return '质量退化'
    case 'PERFORMANCE':
      return '性能退化'
    case 'COST':
      return '成本退化'
    case 'RELIABILITY':
      return '可靠性退化'
    default:
      return dim
  }
}

export function statusTagClass(tone: StatusMeta['tone']): string {
  if (tone === 'success') return 'status-tag status-tag--success'
  if (tone === 'warning') return 'status-tag status-tag--warning'
  if (tone === 'danger') return 'status-tag status-tag--danger'
  return 'status-tag'
}

export function formatLatency(ms?: number | null): string {
  if (ms === null || ms === undefined) return '—'
  return `${ms} ms`
}

export function formatPercent(rate?: number | null): string {
  if (rate === null || rate === undefined) return '—'
  const num = Number(rate)
  if (Number.isNaN(num)) return '—'
  return `${(num * 100).toFixed(1)}%`
}

export function formatPercentDelta(delta?: number | null): string {
  if (delta === null || delta === undefined) return '—'
  const num = Number(delta)
  if (Number.isNaN(num)) return '—'
  const sign = num > 0 ? '+' : ''
  return `${sign}${(num * 100).toFixed(1)} pp`
}

export function formatQualityScore(score?: number | null): string {
  if (score === null || score === undefined) return '—'
  const num = Number(score)
  if (Number.isNaN(num)) return '—'
  return num.toFixed(2)
}

export function formatScoreDelta(delta?: number | null): string {
  if (delta === null || delta === undefined) return '—'
  const num = Number(delta)
  if (Number.isNaN(num)) return '—'
  const sign = num > 0 ? '+' : ''
  return `${sign}${num.toFixed(2)}`
}

export function formatRatio(ratio?: number | null): string {
  if (ratio === null || ratio === undefined) return '—'
  const num = Number(ratio)
  if (Number.isNaN(num)) return '—'
  return `${num.toFixed(2)}x`
}

export function formatCostUsd(cost?: number | null): string {
  if (cost === null || cost === undefined) return '$0.0000'
  const num = Number(cost)
  if (Number.isNaN(num)) return '—'
  if (num === 0) return '$0.0000'
  if (num < 0.0001) return `$${num.toFixed(6)}`
  return `$${num.toFixed(4)}`
}

export function formatBudgetReason(reason?: string | null): string {
  if (reason === 'COST_BUDGET_EXCEEDED') return '触发费用预算上限'
  if (reason === 'TOKEN_BUDGET_EXCEEDED') return '触发 Token 预算上限'
  return reason || '触发预算上限'
}

export function gateStatusMeta(status?: string | null): StatusMeta {
  if (status === 'PASSED') {
    return { label: '放行 PASSED', tone: 'success', icon: 'shield-check' }
  }
  return { label: '拦截 BLOCKED', tone: 'danger', icon: 'alert-circle' }
}

export function retrievalModeLabel(mode?: string | null): string {
  switch (mode) {
    case 'BM25':
      return 'BM25 词法'
    case 'VECTOR':
      return '余弦向量'
    case 'HYBRID':
      return '混合检索'
    default:
      return mode || '—'
  }
}

export function evaluatorTypeLabel(type: string): string {
  if (type === 'llm_judge') return 'LLM-as-a-Judge'
  return type
}

export function costAccountingLabel(status?: string | null): string {
  switch (status) {
    case 'REPORTED':
      return '实报定价'
    case 'ESTIMATED':
      return '估算定价'
    case 'KNOWN_ZERO':
      return '已知零费用'
    case 'UNKNOWN':
      return '费用未知'
    default:
      return ''
  }
}
