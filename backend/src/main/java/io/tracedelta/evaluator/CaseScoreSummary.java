package io.tracedelta.evaluator;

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
        List<EvalScoreEntity> persistedScores) {

    public static CaseScoreSummary unscored() {
        return new CaseScoreSummary(EvalScoreConclusion.UNSCORED, null, 0, 0, null, null, List.of());
    }
}
