package io.tracedelta.runner;

import java.math.BigDecimal;

public record RescoreRunRequest(
        String name,
        Boolean ruleEvalEnabled,
        Boolean llmJudgeEnabled,
        Long judgeProviderId,
        String judgeModel,
        String judgePromptTemplate,
        Integer judgePassMinRawScore,
        Integer concurrency,
        Double rateLimitPerSec,
        Integer rateLimitBurst,
        BigDecimal maxCostUsd,
        Long maxTotalTokens,
        Long gateRuleId) {
}
