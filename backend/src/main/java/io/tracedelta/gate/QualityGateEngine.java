package io.tracedelta.gate;

import io.tracedelta.report.DiffComparabilitySummary;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.EvalRunEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class QualityGateEngine {

    private static final Set<GateMetric> SCORING_SENSITIVE_DIFF_METRICS = EnumSet.of(
            GateMetric.FUNCTIONAL_REGRESSIONS,
            GateMetric.QUALITY_REGRESSIONS,
            GateMetric.PASS_RATE_DELTA,
            GateMetric.AVG_QUALITY_DELTA);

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
            if (c.metric() == GateMetric.TOTAL_COST_USD
                    && CostAccountingStatus.UNKNOWN.name().equals(run.getCostAccountingStatus())) {
                triggers.add(new GateCheckTrigger(
                        c.metric(),
                        c.operator(),
                        c.threshold(),
                        null,
                        false,
                        "总费用口径为 UNKNOWN（存在未配置定价的外部调用），严格费用门禁拒绝放行（需 "
                                + c.operator().symbol() + " " + formatNum(c.threshold()) + "）"));
                continue;
            }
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
        DiffComparabilitySummary fallback = DiffComparabilitySummary.resolve(diff, null, null, null);
        return evaluateDiff(conditions, diff, fallback);
    }

    public GateEvaluationOutcome evaluateDiff(
            List<GateCondition> conditions,
            EvalDiffReportEntity diff,
            DiffComparabilitySummary comp) {
        DiffComparabilitySummary effective = comp != null
                ? comp
                : DiffComparabilitySummary.resolve(diff, null, null, null);

        List<GateCheckTrigger> triggers = new ArrayList<>(conditions.size() + 4);
        int passedCount = 0;

        // 1. Evaluate user-configured conditions on strict comparable-intersection metrics
        boolean explicitAligned = false;
        boolean explicitFairAligned = false;
        boolean explicitCoverage = false;
        boolean explicitScoringCompat = false;
        boolean needsScoringCompat = false;

        for (GateCondition c : conditions) {
            if (c.metric() == GateMetric.ALIGNED_CASES) explicitAligned = true;
            if (c.metric() == GateMetric.FAIR_ALIGNED_CASES) explicitFairAligned = true;
            if (c.metric() == GateMetric.PAIRED_COVERAGE_RATIO) explicitCoverage = true;
            if (c.metric() == GateMetric.SCORING_CONFIG_COMPATIBLE) explicitScoringCompat = true;
            if (SCORING_SENSITIVE_DIFF_METRICS.contains(c.metric())) needsScoringCompat = true;

            BigDecimal actual = extractDiffMetric(c.metric(), effective);
            GateCheckTrigger trigger = evaluateSingle(c, actual);
            triggers.add(trigger);
            if (trigger.passed()) {
                passedCount++;
            }
        }

        // 2. Strict Diff comparability guardrails (Fail-Closed pre-checks)
        if (!explicitAligned && effective.alignedCases() <= 0) {
            triggers.add(new GateCheckTrigger(
                    GateMetric.ALIGNED_CASES,
                    GateOperator.GTE,
                    BigDecimal.ONE,
                    BigDecimal.ZERO,
                    false,
                    "共同用例数为 0（基准独有 " + effective.baseOnlyCases() + " 条、候选独有 "
                            + effective.candidateOnlyCases() + " 条），无有效交集，严格门禁拒绝放行"));
        } else if (!explicitFairAligned && effective.fairAlignedCases() <= 0) {
            triggers.add(new GateCheckTrigger(
                    GateMetric.FAIR_ALIGNED_CASES,
                    GateOperator.GTE,
                    BigDecimal.ONE,
                    BigDecimal.ZERO,
                    false,
                    "同 case_key 且同 case_hash 的可比样本数为 0（共同用例 " + effective.alignedCases()
                            + " 条中存在 " + effective.unfairCases() + " 条哈希变更），严格门禁拒绝放行"));
        }

        if (!explicitCoverage && effective.pairedCoverageRatio().compareTo(BigDecimal.ONE) < 0) {
            String pct = effective.pairedCoverageRatio()
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP)
                    .stripTrailingZeros()
                    .toPlainString();
            triggers.add(new GateCheckTrigger(
                    GateMetric.PAIRED_COVERAGE_RATIO,
                    GateOperator.GTE,
                    BigDecimal.ONE,
                    effective.pairedCoverageRatio(),
                    false,
                    "配对覆盖率不足（实际 " + pct + "%，严格门禁要求 100%）：共同 " + effective.alignedCases()
                            + " 条、可比 " + effective.fairAlignedCases() + " 条、哈希变更 " + effective.unfairCases()
                            + " 条、基准独有 " + effective.baseOnlyCases() + " 条、候选独有 " + effective.candidateOnlyCases()
                            + " 条"));
        }

        if (needsScoringCompat && !explicitScoringCompat && !Boolean.TRUE.equals(effective.scoringConfigCompatible())) {
            String reason = effective.scoringCompatibilityReason() != null && !effective.scoringCompatibilityReason().isBlank()
                    ? effective.scoringCompatibilityReason()
                    : "无法确认基准与候选评分配置兼容，涉及功能/质量判定时严格门禁拒绝放行";
            BigDecimal actualCompat = effective.scoringConfigCompatible() == null ? null : BigDecimal.ZERO;
            triggers.add(new GateCheckTrigger(
                    GateMetric.SCORING_CONFIG_COMPATIBLE,
                    GateOperator.GTE,
                    BigDecimal.ONE,
                    actualCompat,
                    false,
                    reason));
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
            case TOTAL_COST_USD -> {
                if (CostAccountingStatus.UNKNOWN.name().equals(run.getCostAccountingStatus())) {
                    yield null;
                }
                yield run.getTotalCostUsd();
            }
            default -> throw new IllegalArgumentException("Metric " + metric + " is not applicable to RUN scope");
        };
    }

    private BigDecimal extractDiffMetric(GateMetric metric, DiffComparabilitySummary comp) {
        return switch (metric) {
            case FUNCTIONAL_REGRESSIONS -> toNullableDec(comp.fairFunctionalRegressions());
            case QUALITY_REGRESSIONS -> toNullableDec(comp.fairQualityRegressions());
            case PERFORMANCE_REGRESSIONS -> toNullableDec(comp.fairPerformanceRegressions());
            case COST_REGRESSIONS -> toNullableDec(comp.fairCostRegressions());
            case RELIABILITY_REGRESSIONS -> toNullableDec(comp.fairReliabilityRegressions());
            case PASS_RATE_DELTA -> comp.fairPassRateDelta();
            case AVG_QUALITY_DELTA -> comp.fairAvgQualityScoreDelta();
            case UNFAIR_CASES -> BigDecimal.valueOf(comp.unfairCases());
            case ALIGNED_CASES -> BigDecimal.valueOf(comp.alignedCases());
            case FAIR_ALIGNED_CASES -> BigDecimal.valueOf(comp.fairAlignedCases());
            case PAIRED_COVERAGE_RATIO -> comp.pairedCoverageRatio();
            case SCORING_CONFIG_COMPATIBLE -> comp.scoringConfigCompatible() == null
                    ? null
                    : (comp.scoringConfigCompatible() ? BigDecimal.ONE : BigDecimal.ZERO);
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

    private static BigDecimal toNullableDec(Integer val) {
        return val == null ? null : BigDecimal.valueOf(val);
    }

    private static String formatNum(BigDecimal val) {
        return val == null ? "null" : val.stripTrailingZeros().toPlainString();
    }
}
