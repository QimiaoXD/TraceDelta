import type { TraceDetail, TraceSpanItem } from '../api/trace'

export interface TraceTimingBreakdown {
  targetLatencyMs: number | null
  evaluatorLatencyMs: number | null
  retrievalLatencyMs: number | null
  endToEndDurationMs: number | null
  otherOverheadMs: number | null
  evaluatorSpanCount: number
  hasJudgeEvaluator: boolean
  targetSpanKind: 'LLM_CALL' | 'HTTP_CALL' | null
}

function getLatestAttemptSpans(spans: TraceSpanItem[]): TraceSpanItem[] {
  let maxAttempt = 0
  for (const s of spans) {
    if (s.attemptNo > maxAttempt) {
      maxAttempt = s.attemptNo
    }
  }
  if (maxAttempt <= 0) return spans
  return spans.filter((s) => s.attemptNo === maxAttempt || s.spanKind === 'EVALUATOR')
}

export function extractTraceTimingBreakdown(
  trace: TraceDetail | null | undefined,
  fallbackTargetLatencyMs?: number | null,
): TraceTimingBreakdown {
  const spans = trace?.spans ?? []
  const latestSpans = getLatestAttemptSpans(spans)

  let targetSpanMs = 0
  let hasTargetSpan = false
  let targetSpanKind: 'LLM_CALL' | 'HTTP_CALL' | null = null

  let evalMs = 0
  let evaluatorSpanCount = 0
  let hasJudgeEvaluator = false

  let retrievalMs = 0
  let hasRetrievalSpan = false

  for (const s of latestSpans) {
    if (s.spanKind === 'LLM_CALL' || s.spanKind === 'HTTP_CALL') {
      targetSpanMs += Math.max(0, s.durationMs)
      hasTargetSpan = true
      targetSpanKind = s.spanKind
    } else if (s.spanKind === 'EVALUATOR') {
      evalMs += Math.max(0, s.durationMs)
      evaluatorSpanCount += 1
      if (
        s.spanName.toLowerCase().includes('judge') ||
        (s.attributesJson && s.attributesJson.toLowerCase().includes('llm_judge'))
      ) {
        hasJudgeEvaluator = true
      }
    } else if (s.spanKind === 'RETRIEVAL') {
      retrievalMs += Math.max(0, s.durationMs)
      hasRetrievalSpan = true
    }
  }

  const targetLatencyMs =
    fallbackTargetLatencyMs !== undefined && fallbackTargetLatencyMs !== null
      ? fallbackTargetLatencyMs
      : hasTargetSpan
        ? targetSpanMs
        : null

  const evaluatorLatencyMs = trace ? (evaluatorSpanCount > 0 ? evalMs : 0) : null
  const retrievalLatencyMs = hasRetrievalSpan ? retrievalMs : null
  const endToEndDurationMs = trace ? trace.totalDurationMs : null

  const otherOverheadMs =
    endToEndDurationMs !== null && targetLatencyMs !== null && evaluatorLatencyMs !== null
      ? Math.max(0, endToEndDurationMs - targetLatencyMs - evaluatorLatencyMs - (retrievalLatencyMs ?? 0))
      : null

  return {
    targetLatencyMs,
    evaluatorLatencyMs,
    retrievalLatencyMs,
    endToEndDurationMs,
    otherOverheadMs,
    evaluatorSpanCount,
    hasJudgeEvaluator,
    targetSpanKind,
  }
}

export function isSafeInternalReturnPath(raw: unknown): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith('/diffs/') && !trimmed.startsWith('/runs/')) {
    return null
  }
  if (trimmed.startsWith('//') || trimmed.includes('://')) {
    return null
  }
  return trimmed
}
