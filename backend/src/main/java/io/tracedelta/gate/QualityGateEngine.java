package io.tracedelta.gate;

import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.runner.EvalRunEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class QualityGateEngine {

    public record GateEvaluationOutcome(
            GateStatus status,
            int totalChecks,
            int passedChecks,
            int failedChecks,
            List<GateCheckTrigger> triggers) {
    }

    public GateEvaluationOutcome evaluateRun(List<GateCondition> conditions, EvalRunEntity run) {
        List<GateCheckTrigger> triggers = new ArrayList<>(conditions.size());
        int passedCount = 0;
        for (GateCondition c : conditions) {
            BigDecimal actual = extractRunMetric(c.metric(), run);
            GateCheckTrigger trigger = evaluateSingle(c, actual);
            triggers.add(trigger);
            if (trigger.passed()) {
                passedCount++;
            }
        }
        int total = triggers.size();
        int failed = total - passedCount;
        GateStatus status = failed == 0 ? GateStatus.PASSED : GateStatus.BLOCKED;
        return new GateEvaluationOutcome(status, total, passedCount, failed, triggers);
    }

    public GateEvaluationOutcome evaluateDiff(List<GateCondition> conditions, EvalDiffReportEntity diff) {
        List<GateCheckTrigger> triggers = new ArrayList<>(conditions.size());
        int passedCount = 0;
        for (GateCondition c : conditions) {
            BigDecimal actual = extractDiffMetric(c.metric(), diff);
            GateCheckTrigger trigger = evaluateSingle(c, actual);
            triggers.add(trigger);
            if (trigger.passed()) {
                passedCount++;
            }
        }
        int total = triggers.size();
        int failed = total - passedCount;
        GateStatus status = failed == 0 ? GateStatus.PASSED : GateStatus.BLOCKED;
        return new GateEvaluationOutcome(status, total, passedCount, failed, triggers);
    }

    private GateCheckTrigger evaluateSingle(GateCondition condition, BigDecimal actual) {
        GateMetric metric = condition.metric();
        GateOperator op = condition.operator();
        BigDecimal threshold = condition.threshold();

        // Fail-closed: missing metric cannot satisfy any quality gate condition.
        if (actual == null) {
            String msg = metric.displayName() + "指标缺失，无法满足 " + op.symbol() + " " + formatNum(threshold) + " 的门禁要求";
            return new GateCheckTrigger(metric, op, threshold, null, false, msg);
        }

        int cmp = actual.compareTo(threshold);
        boolean passed = switch (op) {
            case GTE -> cmp >= 0;
            case LTE -> cmp <= 0;
        };

        String msg = passed
                ? metric.displayName() + "实际值 " + formatNum(actual) + " 满足要求（" + op.symbol() + " " + formatNum(threshold) + "）"
                : metric.displayName() + "实际值 " + formatNum(actual) + " 未满足要求（需 " + op.symbol() + " " + formatNum(threshold) + "）";

        return new GateCheckTrigger(metric, op, threshold, actual, passed, msg);
    }

    private BigDecimal extractRunMetric(GateMetric metric, EvalRunEntity run) {
        return switch (metric) {
            case PASS_RATE -> run.getPassRate();
            case AVG_QUALITY_SCORE -> run.getAvgQualityScore();
            case P95_LATENCY_MS -> run.getP95LatencyMs() == null ? null : BigDecimal.valueOf(run.getP95LatencyMs());
            case EXEC_FAILURE_RATE -> computeExecFailureRate(run);
            case TOTAL_COST_USD -> run.getTotalCostUsd() == null ? BigDecimal.ZERO : run.getTotalCostUsd();
            default -> throw new IllegalArgumentException("Metric " + metric + " is not applicable to RUN scope");
        };
    }

    private BigDecimal extractDiffMetric(GateMetric metric, EvalDiffReportEntity diff) {
        return switch (metric) {
            case FUNCTIONAL_REGRESSIONS -> toDec(diff.getFunctionalRegressions());
            case QUALITY_REGRESSIONS -> toDec(diff.getQualityRegressions());
            case PERFORMANCE_REGRESSIONS -> toDec(diff.getPerformanceRegressions());
            case COST_REGRESSIONS -> toDec(diff.getCostRegressions());
            case RELIABILITY_REGRESSIONS -> toDec(diff.getReliabilityRegressions());
            case PASS_RATE_DELTA -> diff.getPassRateDelta();
            case AVG_QUALITY_DELTA -> diff.getAvgQualityScoreDelta();
            case UNFAIR_CASES -> toDec(diff.getUnfairCases());
            default -> throw new IllegalArgumentException("Metric " + metric + " is not applicable to DIFF scope");
        };
    }

    private static BigDecimal computeExecFailureRate(EvalRunEntity run) {
        int total = run.getTotalCases() == null ? 0 : run.getTotalCases();
        if (total <= 0) {
            return null;
        }
        int failed = run.getFailedCases() == null ? 0 : run.getFailedCases();
        int skipped = run.getSkippedCases() == null ? 0 : run.getSkippedCases();
        return BigDecimal.valueOf(failed + skipped)
                .divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal toDec(Integer val) {
        return val == null ? BigDecimal.ZERO : BigDecimal.valueOf(val);
    }

    private static String formatNum(BigDecimal val) {
        return val == null ? "null" : val.stripTrailingZeros().toPlainString();
    }
}
