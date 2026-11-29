package io.tracedelta.evaluator;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record EvalScoreView(
        Long id,
        Long runId,
        Long evalResultId,
        String caseKey,
        String evaluatorType,
        String evaluatorName,
        Integer assertionIndex,
        BigDecimal score,
        Boolean passed,
        String reason,
        String detailJson,
        LocalDateTime createdAt) {

    public static EvalScoreView fromEntity(EvalScoreEntity e) {
        return new EvalScoreView(
                e.getId(),
                e.getRunId(),
                e.getEvalResultId(),
                e.getCaseKey(),
                e.getEvaluatorType(),
                e.getEvaluatorName(),
                e.getAssertionIndex(),
                e.getScore(),
                e.getPassed(),
                e.getReason(),
                e.getDetailJson(),
                e.getCreatedAt());
    }
}
