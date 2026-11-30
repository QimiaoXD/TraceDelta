package io.tracedelta.evaluator.judge;

import java.math.BigDecimal;

public record LlmJudgeOutcome(
        Integer rawScore,
        BigDecimal normalizedScore,
        boolean passed,
        String reason,
        String judgeModel,
        long latencyMs,
        int inputTokens,
        int outputTokens,
        BigDecimal estimatedCostUsd,
        String errorType) {

    public static LlmJudgeOutcome failure(
            String judgeModel,
            long latencyMs,
            int inputTokens,
            int outputTokens,
            BigDecimal cost,
            String errorType,
            String reason) {
        return new LlmJudgeOutcome(
                null,
                BigDecimal.ZERO.setScale(4),
                false,
                reason,
                judgeModel,
                latencyMs,
                inputTokens,
                outputTokens,
                cost == null ? BigDecimal.ZERO : cost,
                errorType);
    }
}
