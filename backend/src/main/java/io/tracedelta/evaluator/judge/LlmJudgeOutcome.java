package io.tracedelta.evaluator.judge;

import io.tracedelta.runner.CostAccountingStatus;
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
        String errorType,
        CostAccountingStatus costStatus) {

    public LlmJudgeOutcome(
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
        this(
                rawScore,
                normalizedScore,
                passed,
                reason,
                judgeModel,
                latencyMs,
                inputTokens,
                outputTokens,
                estimatedCostUsd,
                errorType,
                estimatedCostUsd == null
                        ? CostAccountingStatus.UNKNOWN
                        : (estimatedCostUsd.signum() > 0 ? CostAccountingStatus.ESTIMATED : CostAccountingStatus.KNOWN_ZERO));
    }

    public static LlmJudgeOutcome failure(
            String judgeModel,
            long latencyMs,
            int inputTokens,
            int outputTokens,
            BigDecimal cost,
            String errorType,
            String reason) {
        return failure(judgeModel, latencyMs, inputTokens, outputTokens, cost, errorType, reason,
                cost == null ? CostAccountingStatus.UNKNOWN
                        : (cost.signum() > 0 ? CostAccountingStatus.ESTIMATED : CostAccountingStatus.KNOWN_ZERO));
    }

    public static LlmJudgeOutcome failure(
            String judgeModel,
            long latencyMs,
            int inputTokens,
            int outputTokens,
            BigDecimal cost,
            String errorType,
            String reason,
            CostAccountingStatus costStatus) {
        CostAccountingStatus resolved = costStatus == null ? CostAccountingStatus.KNOWN_ZERO : costStatus;
        return new LlmJudgeOutcome(
                null,
                BigDecimal.ZERO.setScale(4),
                false,
                reason,
                judgeModel,
                latencyMs,
                inputTokens,
                outputTokens,
                resolved == CostAccountingStatus.UNKNOWN ? null : (cost == null ? BigDecimal.ZERO : cost),
                errorType,
                resolved);
    }
}
