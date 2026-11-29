package io.tracedelta.evaluator;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record EvaluatorBreakdownView(
        String evaluatorType,
        long totalCount,
        long passedCount,
        long failedCount,
        BigDecimal passRate,
        BigDecimal avgScore) {

    public static EvaluatorBreakdownView fromRow(EvaluatorBreakdownRow row) {
        long total = row.getTotalCount() == null ? 0L : row.getTotalCount();
        long passed = row.getPassedCount() == null ? 0L : row.getPassedCount();
        long failed = Math.max(0L, total - passed);
        BigDecimal rate = total > 0L
                ? BigDecimal.valueOf(passed).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP)
                : null;
        BigDecimal avg = row.getAvgScore() == null
                ? null
                : row.getAvgScore().setScale(4, RoundingMode.HALF_UP);
        return new EvaluatorBreakdownView(row.getEvaluatorType(), total, passed, failed, rate, avg);
    }
}
