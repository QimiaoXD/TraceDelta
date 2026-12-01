package io.tracedelta.evaluator;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.tracedelta.provider.ProviderType;
import java.math.BigDecimal;
import java.math.RoundingMode;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvaluationConfigSnapshot(
        boolean ruleEvalEnabled,
        boolean llmJudgeEnabled,
        Long judgeProviderId,
        String judgeProviderName,
        ProviderType judgeProviderType,
        String judgeBaseUrl,
        String judgeModel,
        String judgePricingJson,
        String judgeMockConfigJson,
        String judgePromptTemplate,
        Integer judgePassMinRawScore,
        BigDecimal judgePassThresholdScore) {

    public static final int DEFAULT_JUDGE_PASS_MIN_RAW_SCORE = 4;

    public EvaluationConfigSnapshot(boolean ruleEvalEnabled) {
        this(ruleEvalEnabled, false, null, null, null, null, null, null, null, null,
                DEFAULT_JUDGE_PASS_MIN_RAW_SCORE, normalizeRawScore(DEFAULT_JUDGE_PASS_MIN_RAW_SCORE));
    }

    public static EvaluationConfigSnapshot withJudge(
            boolean ruleEvalEnabled,
            Long judgeProviderId,
            String judgeProviderName,
            ProviderType judgeProviderType,
            String judgeBaseUrl,
            String judgeModel,
            String judgePricingJson,
            String judgeMockConfigJson,
            String judgePromptTemplate,
            Integer judgePassMinRawScore) {
        int effectiveMin = clampMinRawScore(judgePassMinRawScore);
        return new EvaluationConfigSnapshot(
                ruleEvalEnabled,
                true,
                judgeProviderId,
                judgeProviderName,
                judgeProviderType,
                judgeBaseUrl,
                judgeModel,
                judgePricingJson,
                judgeMockConfigJson,
                judgePromptTemplate,
                effectiveMin,
                normalizeRawScore(effectiveMin));
    }

    public int effectivePassMinRawScore() {
        return clampMinRawScore(judgePassMinRawScore);
    }

    public static int clampMinRawScore(Integer raw) {
        if (raw == null) {
            return DEFAULT_JUDGE_PASS_MIN_RAW_SCORE;
        }
        return Math.max(1, Math.min(5, raw));
    }

    public static BigDecimal normalizeRawScore(int rawScore) {
        int clamped = Math.max(1, Math.min(5, rawScore));
        return BigDecimal.valueOf(clamped - 1)
                .divide(BigDecimal.valueOf(4), 4, RoundingMode.HALF_UP);
    }
}
