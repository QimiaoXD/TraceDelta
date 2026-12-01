package io.tracedelta.evaluator;

import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.EvalScoreConclusion;
import java.math.BigDecimal;
import java.util.List;

public record CaseScoreSummary(
        EvalScoreConclusion conclusion,
        BigDecimal qualityScore,
        int totalAssertions,
        int passedAssertions,
        String firstFailedType,
        String firstFailedReason,
        List<EvalScoreEntity> persistedScores,
        String judgeModel,
        Integer judgeRawScore,
        int judgeInputTokens,
        int judgeOutputTokens,
        BigDecimal judgeCostUsd,
        String judgeErrorType,
        CostAccountingStatus judgeCostStatus,
        String judgeProviderType,
        boolean judgeInvoked) {

    public CaseScoreSummary(
            EvalScoreConclusion conclusion,
            BigDecimal qualityScore,
            int totalAssertions,
            int passedAssertions,
            String firstFailedType,
            String firstFailedReason,
            List<EvalScoreEntity> persistedScores) {
        this(
                conclusion,
                qualityScore,
                totalAssertions,
                passedAssertions,
                firstFailedType,
                firstFailedReason,
                persistedScores,
                null,
                null,
                0,
                0,
                BigDecimal.ZERO,
                null,
                CostAccountingStatus.KNOWN_ZERO,
                null,
                false);
    }

    public static CaseScoreSummary unscored() {
        return new CaseScoreSummary(EvalScoreConclusion.UNSCORED, null, 0, 0, null, null, List.of());
    }
}
