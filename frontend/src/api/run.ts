import http, { type ApiResponse } from './http'

export type EvalRunStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'COMPLETED'
  | 'PARTIAL_FAILED'
  | 'FAILED'
  | 'CANCELLED'

export type EvalResultStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'EXEC_SUCCEEDED'
  | 'EXEC_FAILED'
  | 'SKIPPED'

export type EvalScoreConclusion = 'PASSED' | 'FAILED' | 'UNSCORED'
export type CostAccountingStatus = 'REPORTED' | 'ESTIMATED' | 'KNOWN_ZERO' | 'UNKNOWN'

export type EvalAttemptStatus =
  | 'RUNNING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'TIMEOUT'
  | 'INTERRUPTED_UNKNOWN'

export interface EvalRunSummary {
  id: number
  name: string
  runType: string
  sourceRunId: number | null
  status: EvalRunStatus
  statusReason: string | null
  datasetId: number
  datasetNameSnapshot: string
  datasetVersionNo: number
  targetType: string
  providerId: number | null
  httpTargetId: number | null
  ragCorpusId: number | null
  providerNameSnapshot: string
  modelSnapshot: string
  concurrency: number
  totalCases: number
  completedCases: number
  succeededCases: number
  failedCases: number
  skippedCases: number
  totalInputTokens: number
  totalOutputTokens: number
  totalCostUsd: number
  costAccountingStatus?: CostAccountingStatus | null
  targetInputTokens?: number
  targetOutputTokens?: number
  targetCostUsd?: number
  judgeInputTokens?: number
  judgeOutputTokens?: number
  judgeCostUsd?: number
  embeddingInputTokens?: number
  embeddingCostUsd?: number
  avgLatencyMs: number | null
  p95LatencyMs: number | null
  budgetExceeded: boolean
  budgetExceededReason: string | null
  interruptedAttemptCount: number
  rateLimitDegraded: boolean
  cancelRequested: boolean
  traceIncomplete: boolean
  traceDroppedCount: number
  ruleEvalEnabled: boolean
  llmJudgeEnabled: boolean
  gateRuleId: number | null
  scoredCases: number
  passedCases: number
  scoreFailedCases: number
  unscoredCases: number
  passRate: number | null
  avgQualityScore: number | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface EvalRunDetail extends EvalRunSummary {
  datasetVersionId: number
  targetConfigSnapshotJson: string
  evaluatorConfigSnapshotJson: string | null
  maxAttempts: number
  requestTimeoutMs: number
  rateLimitPerSec: number
  rateLimitBurst: number
  maxCostUsd: number | null
  maxTotalTokens: number | null
  retryBaseDelayMs: number
  retryMaxDelayMs: number
  updatedAt: string
}

export interface EvalResultItem {
  id: number
  runId: number
  caseKey: string
  caseHash: string
  traceId: string | null
  status: EvalResultStatus
  scoreConclusion: EvalScoreConclusion
  qualityScore: number | null
  assertionTotal: number
  assertionPassed: number
  attemptCount: number
  hasInterruptedUnknown: boolean
  outputText: string | null
  latencyMs: number | null
  ttftMs: number | null
  inputTokens: number
  outputTokens: number
  estimatedCostUsd: number
  costStatus?: CostAccountingStatus | null
  errorType: string | null
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface EvalAttemptItem {
  id: number
  runId: number
  evalResultId: number
  caseKey: string
  attemptNo: number
  status: EvalAttemptStatus
  latencyMs: number | null
  ttftMs: number | null
  inputTokens: number
  outputTokens: number
  estimatedCostUsd: number
  costStatus?: CostAccountingStatus | null
  errorType: string | null
  errorMessage: string | null
  startedAt: string
  finishedAt: string | null
}

export interface EvalScoreItem {
  id: number
  runId: number
  evalResultId: number
  caseKey: string
  evaluatorType: string
  evaluatorName: string
  assertionIndex: number
  score: number
  passed: boolean
  reason: string | null
  detailJson: string | null
  createdAt: string
}

export interface EvaluatorBreakdownItem {
  evaluatorType: string
  totalCount: number
  passedCount: number
  failedCount: number
  passRate: number | null
  avgScore: number | null
}

export interface CreateEvalRunPayload {
  name?: string
  datasetId: number
  datasetVersionNo: number
  targetType?: 'PROMPT' | 'HTTP' | 'RAG'
  providerId?: number | null
  httpTargetId?: number | null
  model?: string
  systemPrompt?: string
  userPromptTemplate?: string
  concurrency?: number
  maxAttempts?: number
  requestTimeoutMs?: number
  rateLimitPerSec?: number
  rateLimitBurst?: number
  maxCostUsd?: number | null
  maxTotalTokens?: number | null
  ruleEvalEnabled?: boolean
  llmJudgeEnabled?: boolean
  judgeProviderId?: number | null
  judgeModel?: string
  judgePromptTemplate?: string
  judgePassMinRawScore?: number
  gateRuleId?: number | null
  ragCorpusId?: number | null
  ragRetrievalMode?: 'BM25' | 'VECTOR' | 'HYBRID'
  ragTopK?: number
  ragHybridAlpha?: number
  ragEmbeddingProviderId?: number | null
  ragEmbeddingModel?: string
}

export interface RescoreRunPayload {
  name?: string
  ruleEvalEnabled?: boolean
  llmJudgeEnabled?: boolean
  judgeProviderId?: number | null
  judgeModel?: string
  judgePromptTemplate?: string
  judgePassMinRawScore?: number
  concurrency?: number
  rateLimitPerSec?: number
  rateLimitBurst?: number
  maxCostUsd?: number | null
  maxTotalTokens?: number | null
  gateRuleId?: number | null
}

export interface RagRunMetrics {
  runId: number
  corpusId: number | null
  corpusName: string | null
  retrievalMode: string | null
  topK: number | null
  hybridAlpha: number | null
  totalRetrievalSpans: number
  evaluatedCases: number
  hitRateAtK: number | null
  avgRecallAtK: number | null
  mrr: number | null
  avgRetrievalLatencyMs: number | null
}

export function isActiveRunStatus(status: EvalRunStatus): boolean {
  return status === 'PENDING' || status === 'RUNNING'
}

export async function listRunsApi(status?: EvalRunStatus): Promise<EvalRunSummary[]> {
  const { data } = await http.get<ApiResponse<EvalRunSummary[]>>('/runs', {
    params: status ? { status } : undefined,
  })
  return data.data
}

export async function createRunApi(payload: CreateEvalRunPayload): Promise<EvalRunDetail> {
  const { data } = await http.post<ApiResponse<EvalRunDetail>>('/runs', payload)
  return data.data
}

export async function rescoreRunApi(sourceRunId: number, payload: RescoreRunPayload): Promise<EvalRunDetail> {
  const { data } = await http.post<ApiResponse<EvalRunDetail>>(`/runs/${sourceRunId}/rescore`, payload)
  return data.data
}

export async function getRunRagMetricsApi(runId: number): Promise<RagRunMetrics> {
  const { data } = await http.get<ApiResponse<RagRunMetrics>>(`/runs/${runId}/rag-metrics`)
  return data.data
}

export async function getRunDetailApi(id: number): Promise<EvalRunDetail> {
  const { data } = await http.get<ApiResponse<EvalRunDetail>>(`/runs/${id}`)
  return data.data
}

export async function listRunResultsApi(
  id: number,
  params?: { status?: EvalResultStatus; scoreConclusion?: EvalScoreConclusion; q?: string },
): Promise<EvalResultItem[]> {
  const { data } = await http.get<ApiResponse<EvalResultItem[]>>(`/runs/${id}/results`, {
    params,
  })
  return data.data
}

export async function listResultAttemptsApi(
  runId: number,
  resultId: number,
): Promise<EvalAttemptItem[]> {
  const { data } = await http.get<ApiResponse<EvalAttemptItem[]>>(
    `/runs/${runId}/results/${resultId}/attempts`,
  )
  return data.data
}

export async function listResultScoresApi(
  runId: number,
  resultId: number,
): Promise<EvalScoreItem[]> {
  const { data } = await http.get<ApiResponse<EvalScoreItem[]>>(
    `/runs/${runId}/results/${resultId}/scores`,
  )
  return data.data
}

export async function getRunScoreBreakdownApi(runId: number): Promise<EvaluatorBreakdownItem[]> {
  const { data } = await http.get<ApiResponse<EvaluatorBreakdownItem[]>>(
    `/runs/${runId}/score-breakdown`,
  )
  return data.data
}

export async function cancelRunApi(id: number): Promise<EvalRunDetail> {
  const { data } = await http.post<ApiResponse<EvalRunDetail>>(`/runs/${id}/cancel`)
  return data.data
}

export async function deleteRunApi(id: number): Promise<void> {
  await http.delete<ApiResponse<null>>(`/runs/${id}`)
}
