import http, { type ApiResponse } from './http'

export type GateScope = 'RUN' | 'DIFF'
export type GateStatus = 'PASSED' | 'BLOCKED'
export type GateOperator = 'GTE' | 'LTE'

export type GateMetric =
  | 'PASS_RATE'
  | 'AVG_QUALITY_SCORE'
  | 'P95_LATENCY_MS'
  | 'EXEC_FAILURE_RATE'
  | 'TOTAL_COST_USD'
  | 'FUNCTIONAL_REGRESSIONS'
  | 'QUALITY_REGRESSIONS'
  | 'PERFORMANCE_REGRESSIONS'
  | 'COST_REGRESSIONS'
  | 'RELIABILITY_REGRESSIONS'
  | 'PASS_RATE_DELTA'
  | 'AVG_QUALITY_DELTA'
  | 'UNFAIR_CASES'
  | 'ALIGNED_CASES'
  | 'FAIR_ALIGNED_CASES'
  | 'PAIRED_COVERAGE_RATIO'
  | 'SCORING_CONFIG_COMPATIBLE'

export interface GateCondition {
  metric: GateMetric
  operator: GateOperator
  threshold: number
  description?: string | null
}

export interface GateCheckTrigger {
  metric: GateMetric
  operator: GateOperator
  threshold: number
  actualValue: number | null
  passed: boolean
  message: string
}

export interface GateRuleView {
  id: number
  name: string
  description: string | null
  scope: GateScope
  enabled: boolean
  conditions: GateCondition[]
  createdAt: string
  updatedAt: string
}

export interface GateResultView {
  id: number
  gateRuleId: number
  gateRuleNameSnapshot: string
  scope: GateScope
  targetId: number
  targetNameSnapshot: string
  status: GateStatus
  totalChecks: number
  passedChecks: number
  failedChecks: number
  ruleSnapshot: GateCondition[]
  triggers: GateCheckTrigger[]
  evaluatedAt: string
}

export interface GateRuleUpsertPayload {
  name: string
  description?: string | null
  scope: GateScope
  enabled?: boolean
  conditions: GateCondition[]
}

export interface EvaluateGatePayload {
  ruleId: number
  scope: GateScope
  targetId: number
}

export const RUN_GATE_METRICS: { metric: GateMetric; label: string; defaultOp: GateOperator; defaultThreshold: number }[] = [
  { metric: 'PASS_RATE', label: '评分通过率 (0~1)', defaultOp: 'GTE', defaultThreshold: 0.85 },
  { metric: 'AVG_QUALITY_SCORE', label: '平均质量分 (0~1)', defaultOp: 'GTE', defaultThreshold: 0.8 },
  { metric: 'P95_LATENCY_MS', label: 'P95 延迟 (ms)', defaultOp: 'LTE', defaultThreshold: 2000 },
  { metric: 'EXEC_FAILURE_RATE', label: '执行失败率 (0~1)', defaultOp: 'LTE', defaultThreshold: 0.05 },
  { metric: 'TOTAL_COST_USD', label: '总费用 (USD)', defaultOp: 'LTE', defaultThreshold: 1.0 },
]

export const DIFF_GATE_METRICS: { metric: GateMetric; label: string; defaultOp: GateOperator; defaultThreshold: number }[] = [
  { metric: 'FUNCTIONAL_REGRESSIONS', label: '功能退化用例数', defaultOp: 'LTE', defaultThreshold: 0 },
  { metric: 'QUALITY_REGRESSIONS', label: '质量退化用例数', defaultOp: 'LTE', defaultThreshold: 2 },
  { metric: 'PERFORMANCE_REGRESSIONS', label: '性能退化用例数', defaultOp: 'LTE', defaultThreshold: 2 },
  { metric: 'COST_REGRESSIONS', label: '成本退化用例数', defaultOp: 'LTE', defaultThreshold: 2 },
  { metric: 'RELIABILITY_REGRESSIONS', label: '可靠性退化用例数', defaultOp: 'LTE', defaultThreshold: 0 },
  { metric: 'PASS_RATE_DELTA', label: '通过率变化量 (-1~1，可比交集)', defaultOp: 'GTE', defaultThreshold: -0.05 },
  { metric: 'AVG_QUALITY_DELTA', label: '平均质量分变化量 (-1~1，可比交集)', defaultOp: 'GTE', defaultThreshold: -0.05 },
  { metric: 'UNFAIR_CASES', label: '非公平对比用例数', defaultOp: 'LTE', defaultThreshold: 0 },
  { metric: 'ALIGNED_CASES', label: '共同用例数', defaultOp: 'GTE', defaultThreshold: 1 },
  { metric: 'FAIR_ALIGNED_CASES', label: '可比样本数（同 Key 同 Hash）', defaultOp: 'GTE', defaultThreshold: 1 },
  { metric: 'PAIRED_COVERAGE_RATIO', label: '配对覆盖率 (0~1)', defaultOp: 'GTE', defaultThreshold: 1.0 },
  { metric: 'SCORING_CONFIG_COMPATIBLE', label: '评分配置兼容性 (1=兼容)', defaultOp: 'GTE', defaultThreshold: 1 },
]

export async function listGateRulesApi(scope?: GateScope): Promise<GateRuleView[]> {
  const { data } = await http.get<ApiResponse<GateRuleView[]>>('/gates/rules', {
    params: scope ? { scope } : undefined,
  })
  return data.data
}

export async function createGateRuleApi(payload: GateRuleUpsertPayload): Promise<GateRuleView> {
  const { data } = await http.post<ApiResponse<GateRuleView>>('/gates/rules', payload)
  return data.data
}

export async function updateGateRuleApi(id: number, payload: GateRuleUpsertPayload): Promise<GateRuleView> {
  const { data } = await http.put<ApiResponse<GateRuleView>>(`/gates/rules/${id}`, payload)
  return data.data
}

export async function deleteGateRuleApi(id: number): Promise<void> {
  await http.delete<ApiResponse<null>>(`/gates/rules/${id}`)
}

export async function evaluateGateApi(payload: EvaluateGatePayload): Promise<GateResultView> {
  const { data } = await http.post<ApiResponse<GateResultView>>('/gates/evaluate', payload)
  return data.data
}

export async function listGateResultsApi(params?: { scope?: GateScope; targetId?: number }): Promise<GateResultView[]> {
  const { data } = await http.get<ApiResponse<GateResultView[]>>('/gates/results', { params })
  return data.data
}
