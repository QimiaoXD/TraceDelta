package io.tracedelta.target;

import io.tracedelta.provider.llm.LlmResponse;
import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.UsageCategory;
import io.tracedelta.trace.SpanDraft;
import java.math.BigDecimal;
import java.util.List;

public record TargetExecutionResult(
        LlmResponse response,
        List<SpanDraft> spans,
        List<AuxiliaryUsage> auxiliaryUsages) {

    public record AuxiliaryUsage(
            UsageCategory category,
            String providerType,
            String modelName,
            int inputTokens,
            int outputTokens,
            BigDecimal costUsd,
            CostAccountingStatus costStatus) {}

    public TargetExecutionResult {
        spans = spans == null ? List.of() : List.copyOf(spans);
        auxiliaryUsages = auxiliaryUsages == null ? List.of() : List.copyOf(auxiliaryUsages);
    }

    public TargetExecutionResult(LlmResponse response, List<SpanDraft> spans) {
        this(response, spans, List.of());
    }

    public TargetExecutionResult(LlmResponse response) {
        this(response, List.of(), List.of());
    }
}
