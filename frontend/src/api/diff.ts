import http, { type ApiResponse } from './http'

export type RegressionDimension =
  | 'FUNCTIONAL'
  | 'QUALITY'
  | 'PERFORMANCE'
  | 'COST'
  | 'RELIABILITY'

export type DiffAlignmentStatus = 'ALIGNED' | 'BASE_ONLY' | 'CANDIDATE_ONLY'

export interface DiffThresholds {
  qualityDropThreshold?: number
  latencyRatioThreshold?: number
  latencyMinDeltaMs?: number
  tokenRatioThreshold?: number
  tokenMinDelta?: number
  costRatioThreshold?: number
  costMinDeltaUsd?: number
}

export interface EvaluatorDeltaItem {
  evaluatorType: string
  baseTotal: number
  basePassed: number
  basePassRate: number | null
  candidateTotal: number
  candidatePassed: number
  candidatePassRate: number | null
  passRateDelta: number | null
}

export interface DiagnosticClue {
  code: string
  severity: 'HIGH' | 'MEDIUM' | 'INFO' | string
  dimension: string
  spanKind: string | null
  summary: string
  evidence: Record<string, unknown>
}

export interface CaseDiagnostics {
  primaryStep: string | null
  clues: DiagnosticClue[]
}

export interface DiffReportSummary {
  id: number
  name: string
  baseRunId: number
  candidateRunId: number
  baseRunNameSnapshot: string
  candidateRunNameSnapshot: string
  alignedCases: number
  fairAlignedCases: number
  unfairCases: number
  baseOnlyCases: number
  candidateOnlyCases: number
  functionalRegressions: number
  functionalImprovements: number
  qualityRegressions: number
  qualityImprovements: number
  performanceRegressions: number
  costRegressions: number
  reliabilityRegressions: number
  reliabilityImprovements: number
  basePassRate: number | null
  candidatePassRate: number | null
  passRateDelta: number | null
  baseAvgQualityScore: number | null
  candidateAvgQualityScore: number | null
  avgQualityScoreDelta: number | null
  pairedCoverageRatio?: number | null
  scoringConfigCompatible?: boolean | null
  fairPassRateDelta?: number | null
  createdAt: string
}

export interface DiffReportDetail extends DiffReportSummary {
  baseDatasetSnapshot: string | null
  candidateDatasetSnapshot: string | null
  baseModelSnapshot: string | null
  candidateModelSnapshot: string | null
  baseTraceIncomplete: boolean
  candidateTraceIncomplete: boolean
  thresholds: Required<DiffThresholds>
  baseAvgLatencyMs: number | null
  candidateAvgLatencyMs: number | null
  baseP95LatencyMs: number | null
  candidateP95LatencyMs: number | null
  baseTotalTokens: number
  candidateTotalTokens: number
  baseTotalCostUsd: number
  candidateTotalCostUsd: number
  baseExecFailureRate: number | null
  candidateExecFailureRate: number | null
  evaluatorDeltas: EvaluatorDeltaItem[]
  scoringCompatibilityReason?: string | null
  fairBasePassRate?: number | null
  fairCandidatePassRate?: number | null
  fairBaseAvgQualityScore?: number | null
  fairCandidateAvgQualityScore?: number | null
  fairAvgQualityScoreDelta?: number | null
  fairFunctionalRegressions?: number | null
  fairQualityRegressions?: number | null
  fairPerformanceRegressions?: number | null
  fairCostRegressions?: number | null
  fairReliabilityRegressions?: number | null
}

export interface DiffCaseItem {
  id: number
  diffId: number
  caseKey: string
  alignmentStatus: DiffAlignmentStatus
  fairComparison: boolean
  baseResultId: number | null
  candidateResultId: number | null
  baseTraceId: string | null
  candidateTraceId: string | null
  baseCaseHash: string | null
  candidateCaseHash: string | null
  baseStatus: string | null
  candidateStatus: string | null
  baseScoreConclusion: string | null
  candidateScoreConclusion: string | null
  baseQualityScore: number | null
  candidateQualityScore: number | null
  qualityDelta: number | null
  baseLatencyMs: number | null
  candidateLatencyMs: number | null
  latencyRatio: number | null
  baseTokens: number | null
  candidateTokens: number | null
  tokenRatio: number | null
  baseCostUsd: number | null
  candidateCostUsd: number | null
  costRatio: number | null
  functionalRegressed: boolean
  functionalImproved: boolean
  qualityRegressed: boolean
  qualityImproved: boolean
  performanceRegressed: boolean
  costRegressed: boolean
  reliabilityRegressed: boolean
  reliabilityImproved: boolean
  anyRegressed: boolean
  regressedDimensions: RegressionDimension[]
  diagnostics: CaseDiagnostics
}

export interface CreateDiffPayload {
  name?: string
  baseRunId: number
  candidateRunId: number
  thresholds?: DiffThresholds
  gateRuleId?: number | null
}

export async function listDiffsApi(): Promise<DiffReportSummary[]> {
  const { data } = await http.get<ApiResponse<DiffReportSummary[]>>('/diffs')
  return data.data
}

export async function createDiffApi(payload: CreateDiffPayload): Promise<DiffReportDetail> {
  const { data } = await http.post<ApiResponse<DiffReportDetail>>('/diffs', payload)
  return data.data
}

export async function getDiffDetailApi(id: number): Promise<DiffReportDetail> {
  const { data } = await http.get<ApiResponse<DiffReportDetail>>(`/diffs/${id}`)
  return data.data
}

export async function listDiffCasesApi(
  id: number,
  params?: {
    dimension?: RegressionDimension
    onlyRegressed?: boolean
    alignment?: DiffAlignmentStatus
    fairOnly?: boolean
    q?: string
  },
): Promise<DiffCaseItem[]> {
  const { data } = await http.get<ApiResponse<DiffCaseItem[]>>(`/diffs/${id}/cases`, {
    params,
  })
  return data.data
}

export async function deleteDiffApi(id: number): Promise<void> {
  await http.delete<ApiResponse<null>>(`/diffs/${id}`)
}
