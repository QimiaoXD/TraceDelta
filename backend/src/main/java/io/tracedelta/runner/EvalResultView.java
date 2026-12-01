package io.tracedelta.runner;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record EvalResultView(
        Long id,
        Long runId,
        String caseKey,
        String caseHash,
        String traceId,
        String status,
        String scoreConclusion,
        BigDecimal qualityScore,
        Integer assertionTotal,
        Integer assertionPassed,
        Integer attemptCount,
        Boolean hasInterruptedUnknown,
        String outputText,
        Long latencyMs,
        Long ttftMs,
        Integer inputTokens,
        Integer outputTokens,
        BigDecimal estimatedCostUsd,
        String costStatus,
        String errorType,
        String errorMessage,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {

    public static EvalResultView fromEntity(EvalResultEntity e) {
        return new EvalResultView(
                e.getId(),
                e.getRunId(),
                e.getCaseKey(),
                e.getCaseHash(),
                e.getTraceId(),
                e.getStatus(),
                e.getScoreConclusion(),
                e.getQualityScore(),
                e.getAssertionTotal() == null ? 0 : e.getAssertionTotal(),
                e.getAssertionPassed() == null ? 0 : e.getAssertionPassed(),
                e.getAttemptCount(),
                e.getHasInterruptedUnknown(),
                e.getOutputText(),
                e.getLatencyMs(),
                e.getTtftMs(),
                e.getInputTokens(),
                e.getOutputTokens(),
                e.getEstimatedCostUsd(),
                e.getCostStatus(),
                e.getErrorType(),
                e.getErrorMessage(),
                e.getStartedAt(),
                e.getFinishedAt());
    }
}
