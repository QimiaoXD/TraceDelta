package io.tracedelta.provider.llm;

import io.tracedelta.runner.CostAccountingStatus;
import java.math.BigDecimal;

public record LlmResponse(
        String content,
        long latencyMs,
        Long ttftMs,
        int inputTokens,
        int outputTokens,
        BigDecimal estimatedCost,
        LlmErrorType errorType,
        String errorMessage,
        CostAccountingStatus costStatus) {

    public LlmResponse(
            String content,
            long latencyMs,
            Long ttftMs,
            int inputTokens,
            int outputTokens,
            BigDecimal estimatedCost,
            LlmErrorType errorType,
            String errorMessage) {
        this(
                content,
                latencyMs,
                ttftMs,
                inputTokens,
                outputTokens,
                estimatedCost,
                errorType,
                errorMessage,
                inferDefaultStatus(estimatedCost, errorType));
    }

    public static LlmResponse ok(
            String content,
            long latencyMs,
            int inputTokens,
            int outputTokens,
            BigDecimal estimatedCost) {
        return ok(content, latencyMs, inputTokens, outputTokens, estimatedCost,
                inferDefaultStatus(estimatedCost, LlmErrorType.NONE));
    }

    public static LlmResponse ok(
            String content,
            long latencyMs,
            int inputTokens,
            int outputTokens,
            BigDecimal estimatedCost,
            CostAccountingStatus costStatus) {
        CostAccountingStatus resolved = costStatus == null
                ? inferDefaultStatus(estimatedCost, LlmErrorType.NONE)
                : costStatus;
        BigDecimal safeCost = resolved == CostAccountingStatus.UNKNOWN
                ? null
                : (estimatedCost == null ? BigDecimal.ZERO : estimatedCost);
        return new LlmResponse(
                content,
                latencyMs,
                null,
                inputTokens,
                outputTokens,
                safeCost,
                LlmErrorType.NONE,
                null,
                resolved);
    }

    public static LlmResponse failure(long latencyMs, LlmErrorType errorType, String errorMessage) {
        return new LlmResponse(
                null,
                latencyMs,
                null,
                0,
                0,
                BigDecimal.ZERO,
                errorType,
                errorMessage,
                CostAccountingStatus.KNOWN_ZERO);
    }

    private static CostAccountingStatus inferDefaultStatus(BigDecimal cost, LlmErrorType errorType) {
        if (errorType != null && errorType != LlmErrorType.NONE) {
            return CostAccountingStatus.KNOWN_ZERO;
        }
        if (cost == null) {
            return CostAccountingStatus.UNKNOWN;
        }
        return cost.signum() > 0 ? CostAccountingStatus.ESTIMATED : CostAccountingStatus.KNOWN_ZERO;
    }
}
