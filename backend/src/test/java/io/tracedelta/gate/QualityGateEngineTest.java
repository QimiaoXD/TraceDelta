package io.tracedelta.gate;

import static org.assertj.core.api.Assertions.assertThat;

import io.tracedelta.report.DiffComparabilitySummary;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.runner.EvalRunEntity;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class QualityGateEngineTest {

    private final QualityGateEngine engine = new QualityGateEngine();

    @Test
    void passesRunGateWhenAllConditionsMet() {
        EvalRunEntity run = new EvalRunEntity();
        run.setId(1L);
        run.setName("good-run");
        run.setTotalCases(10);
        run.setSucceededCases(10);
        run.setFailedCases(0);
        run.setSkippedCases(0);
        run.setPassRate(new BigDecimal("0.9000"));
        run.setAvgQualityScore(new BigDecimal("0.9200"));
        run.setP95LatencyMs(320L);
        run.setTotalCostUsd(new BigDecimal("0.050000"));

        List<GateCondition> conditions = List.of(
                new GateCondition(GateMetric.PASS_RATE, GateOperator.GTE, new BigDecimal("0.85")),
                new GateCondition(GateMetric.AVG_QUALITY_SCORE, GateOperator.GTE, new BigDecimal("0.80")),
                new GateCondition(GateMetric.P95_LATENCY_MS, GateOperator.LTE, new BigDecimal("500")),
                new GateCondition(GateMetric.EXEC_FAILURE_RATE, GateOperator.LTE, new BigDecimal("0.05")),
                new GateCondition(GateMetric.TOTAL_COST_USD, GateOperator.LTE, new BigDecimal("0.10")));

        QualityGateEngine.GateEvaluationOutcome outcome = engine.evaluateRun(conditions, run);
        assertThat(outcome.status()).isEqualTo(GateStatus.PASSED);
        assertThat(outcome.totalChecks()).isEqualTo(5);
        assertThat(outcome.passedChecks()).isEqualTo(5);
        assertThat(outcome.failedChecks()).isEqualTo(0);
        assertThat(outcome.triggers()).allSatisfy(t -> assertThat(t.passed()).isTrue());
    }

    @Test
    void blocksRunGateOnNullMetricsAndThresholdViolations() {
        EvalRunEntity unscoredRun = new EvalRunEntity();
        unscoredRun.setId(2L);
        unscoredRun.setName("unscored-run");
        unscoredRun.setTotalCases(4);
        unscoredRun.setSucceededCases(3);
        unscoredRun.setFailedCases(1);
        unscoredRun.setSkippedCases(0);
        unscoredRun.setPassRate(null);
        unscoredRun.setAvgQualityScore(null);
        unscoredRun.setP95LatencyMs(1200L);
        unscoredRun.setTotalCostUsd(BigDecimal.ZERO);

        List<GateCondition> conditions = List.of(
                new GateCondition(GateMetric.PASS_RATE, GateOperator.GTE, new BigDecimal("0.80")),
                new GateCondition(GateMetric.P95_LATENCY_MS, GateOperator.LTE, new BigDecimal("500")),
                new GateCondition(GateMetric.EXEC_FAILURE_RATE, GateOperator.LTE, new BigDecimal("0.10")));

        QualityGateEngine.GateEvaluationOutcome outcome = engine.evaluateRun(conditions, unscoredRun);
        assertThat(outcome.status()).isEqualTo(GateStatus.BLOCKED);
        assertThat(outcome.failedChecks()).isEqualTo(3);
        assertThat(outcome.triggers().get(0).actualValue()).isNull();
        assertThat(outcome.triggers().get(0).passed()).isFalse();
        assertThat(outcome.triggers().get(0).message()).contains("缺失");
        assertThat(outcome.triggers().get(1).actualValue()).isEqualByComparingTo("1200");
        assertThat(outcome.triggers().get(2).actualValue()).isEqualByComparingTo("0.2500");
    }

    @Test
    void evaluatesDiffGateConditionsIncludingRegressionsAndFairness() {
        EvalDiffReportEntity diff = new EvalDiffReportEntity();
        diff.setId(11L);
        diff.setName("v1 vs v2");
        diff.setAlignedCases(10);
        diff.setFairAlignedCases(9);
        diff.setUnfairCases(1);
        diff.setBaseOnlyCases(0);
        diff.setCandidateOnlyCases(0);
        diff.setFunctionalRegressions(2);
        diff.setQualityRegressions(1);
        diff.setPerformanceRegressions(0);
        diff.setCostRegressions(0);
        diff.setReliabilityRegressions(0);
        diff.setPassRateDelta(new BigDecimal("-0.1250"));
        diff.setAvgQualityScoreDelta(new BigDecimal("-0.0800"));

        DiffComparabilitySummary comp = new DiffComparabilitySummary(
                10, 9, 1, 0, 0,
                new BigDecimal("0.9000"),
                true, null,
                new BigDecimal("0.8889"), new BigDecimal("0.7639"), new BigDecimal("-0.1250"),
                new BigDecimal("0.9000"), new BigDecimal("0.8200"), new BigDecimal("-0.0800"),
                2, 1, 0, 0, 0);

        List<GateCondition> conditions = List.of(
                new GateCondition(GateMetric.FUNCTIONAL_REGRESSIONS, GateOperator.LTE, BigDecimal.ZERO),
                new GateCondition(GateMetric.PERFORMANCE_REGRESSIONS, GateOperator.LTE, BigDecimal.ZERO),
                new GateCondition(GateMetric.PASS_RATE_DELTA, GateOperator.GTE, new BigDecimal("-0.05")),
                new GateCondition(GateMetric.UNFAIR_CASES, GateOperator.LTE, BigDecimal.ZERO));

        QualityGateEngine.GateEvaluationOutcome outcome = engine.evaluateDiff(conditions, diff, comp);
        assertThat(outcome.status()).isEqualTo(GateStatus.BLOCKED);
        assertThat(outcome.passedChecks()).isEqualTo(1);
        // 3 user conditions failed + 1 strict coverage pre-check failed (9/10 < 1.0)
        assertThat(outcome.failedChecks()).isEqualTo(4);
        assertThat(outcome.triggers().get(0).passed()).isFalse();
        assertThat(outcome.triggers().get(1).passed()).isTrue();
        assertThat(outcome.triggers().get(2).passed()).isFalse();
        assertThat(outcome.triggers().get(3).passed()).isFalse();
        assertThat(outcome.triggers().get(4).metric()).isEqualTo(GateMetric.PAIRED_COVERAGE_RATIO);
        assertThat(outcome.triggers().get(4).passed()).isFalse();
    }
}
