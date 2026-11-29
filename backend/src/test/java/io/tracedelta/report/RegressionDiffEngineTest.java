package io.tracedelta.report;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvaluatorBreakdownRow;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultStatus;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalScoreConclusion;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RegressionDiffEngineTest {

    private RegressionDiffEngine engine;
    private DiffThresholds defaultThresholds;

    @BeforeEach
    void setUp() {
        engine = new RegressionDiffEngine(new SpanDiagnosticAnalyzer(), new ObjectMapper());
        defaultThresholds = DiffThresholds.fromProperties(new DiffProperties());
    }

    @Test
    void computesAllFiveDimensionsImprovementsFairnessAndAlignmentSeparately() {
        EvalRunEntity baseRun = buildRun(1L, "base", 7, 1, 0, "0.8000", "0.8500", 100L, 150L, 500L, "0.010000");
        EvalRunEntity candRun = buildRun(2L, "cand", 7, 1, 0, "0.6000", "0.6500", 220L, 400L, 800L, "0.025000");

        List<EvalResultEntity> baseResults = List.of(
                // k1: functional + quality regression (PASSED 1.0 -> FAILED 0.5)
                res(11L, "k1", "h1", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 50L, 50, 50, "0.001000"),
                // k2: performance regression (100ms -> 260ms, 2.6x >= 1.5x & +160ms >= 100ms)
                res(12L, "k2", "h2", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 100L, 50, 50, "0.001000"),
                // k3: noise-floor latency jitter (2ms -> 5ms) must NOT trigger performance regression
                res(13L, "k3", "h3", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 2L, 50, 50, "0.001000"),
                // k4: zero-base latency + cost regression (0ms -> 250ms, 100 -> 160 tokens, $0 -> $0)
                res(14L, "k4", "h4", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 0L, 50, 50, "0.000000"),
                // k5: reliability regression (EXEC_SUCCEEDED/PASSED -> EXEC_FAILED/UNSCORED; MUST NOT count as functional!)
                res(15L, "k5", "h5", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 40L, 50, 50, "0.001000"),
                // k6: functional & quality improvement + unfair case_hash mismatch
                res(16L, "k6", "h6-old", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.FAILED, "0.0000", 40L, 50, 50, "0.001000"),
                // k7: BASE_ONLY
                res(17L, "k7-base-only", "h7", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 40L, 50, 50, "0.001000"));

        List<EvalResultEntity> candResults = List.of(
                res(21L, "k1", "h1", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.FAILED, "0.5000", 55L, 50, 50, "0.001000"),
                res(22L, "k2", "h2", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 260L, 50, 50, "0.001000"),
                res(23L, "k3", "h3", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 5L, 50, 50, "0.001000"),
                res(24L, "k4", "h4", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 250L, 80, 80, "0.000000"),
                res(25L, "k5", "h5", EvalResultStatus.EXEC_FAILED, EvalScoreConclusion.UNSCORED, null, null, 0, 0, "0.000000"),
                res(26L, "k6", "h6-new", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 40L, 50, 50, "0.001000"),
                // k8: CANDIDATE_ONLY
                res(28L, "k8-cand-only", "h8", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED, "1.0000", 40L, 50, 50, "0.001000"));

        EvaluatorBreakdownRow baseJson = breakdownRow("json_valid", 6, 6, "1.0000");
        EvaluatorBreakdownRow candJson = breakdownRow("json_valid", 6, 4, "0.6667");

        DiffComputationResult result = engine.compute(
                baseRun,
                candRun,
                baseResults,
                candResults,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                List.of(baseJson),
                List.of(candJson),
                defaultThresholds,
                null);

        EvalDiffReportEntity report = result.report();
        assertThat(report.getAlignedCases()).isEqualTo(6);
        assertThat(report.getFairAlignedCases()).isEqualTo(5);
        assertThat(report.getUnfairCases()).isEqualTo(1);
        assertThat(report.getBaseOnlyCases()).isEqualTo(1);
        assertThat(report.getCandidateOnlyCases()).isEqualTo(1);

        assertThat(report.getFunctionalRegressions()).isEqualTo(1); // k1 only (NOT k5!)
        assertThat(report.getFunctionalImprovements()).isEqualTo(1); // k6
        assertThat(report.getQualityRegressions()).isEqualTo(1); // k1
        assertThat(report.getQualityImprovements()).isEqualTo(1); // k6
        assertThat(report.getPerformanceRegressions()).isEqualTo(2); // k2, k4 (NOT k3!)
        assertThat(report.getCostRegressions()).isEqualTo(1); // k4 (100 -> 160 tokens)
        assertThat(report.getReliabilityRegressions()).isEqualTo(1); // k5

        assertThat(report.getPassRateDelta()).isEqualByComparingTo("-0.2000");
        assertThat(report.getAvgQualityScoreDelta()).isEqualByComparingTo("-0.2000");

        EvalDiffCaseEntity k3 = findCase(result.cases(), "k3");
        assertThat(k3.getPerformanceRegressed()).isFalse();
        assertThat(k3.getAnyRegressed()).isFalse();

        EvalDiffCaseEntity k4 = findCase(result.cases(), "k4");
        assertThat(k4.getLatencyRatio()).isNull(); // zero-base safe!
        assertThat(k4.getPerformanceRegressed()).isTrue();
        assertThat(k4.getCostRegressed()).isTrue();

        EvalDiffCaseEntity k5 = findCase(result.cases(), "k5");
        assertThat(k5.getReliabilityRegressed()).isTrue();
        assertThat(k5.getFunctionalRegressed()).isFalse();

        EvalDiffCaseEntity k6 = findCase(result.cases(), "k6");
        assertThat(k6.getFairComparison()).isFalse();
        assertThat(k6.getFunctionalImproved()).isTrue();

        assertThat(result.evaluatorDeltas()).hasSize(1);
        assertThat(result.evaluatorDeltas().get(0).evaluatorType()).isEqualTo("json_valid");
        assertThat(result.evaluatorDeltas().get(0).passRateDelta()).isEqualByComparingTo("-0.3333");
    }

    private EvalDiffCaseEntity findCase(List<EvalDiffCaseEntity> list, String key) {
        return list.stream().filter(c -> key.equals(c.getCaseKey())).findFirst().orElseThrow();
    }

    private EvalRunEntity buildRun(
            long id, String name, int total, int failed, int skipped,
            String passRate, String avgQuality, Long avgLat, Long p95Lat, long tokens, String cost) {
        EvalRunEntity r = new EvalRunEntity();
        r.setId(id);
        r.setName(name);
        r.setTotalCases(total);
        r.setFailedCases(failed);
        r.setSkippedCases(skipped);
        r.setPassRate(new BigDecimal(passRate));
        r.setAvgQualityScore(new BigDecimal(avgQuality));
        r.setAvgLatencyMs(avgLat);
        r.setP95LatencyMs(p95Lat);
        r.setTotalInputTokens(tokens / 2);
        r.setTotalOutputTokens(tokens - tokens / 2);
        r.setTotalCostUsd(new BigDecimal(cost));
        r.setTraceIncomplete(false);
        return r;
    }

    private EvalResultEntity res(
            long id, String key, String hash, EvalResultStatus status, EvalScoreConclusion conclusion,
            String quality, Long latencyMs, int inTok, int outTok, String cost) {
        EvalResultEntity r = new EvalResultEntity();
        r.setId(id);
        r.setCaseKey(key);
        r.setCaseHash(hash);
        r.setTraceId("a".repeat(32));
        r.setStatus(status.name());
        r.setScoreConclusion(conclusion.name());
        r.setQualityScore(quality == null ? null : new BigDecimal(quality));
        r.setLatencyMs(latencyMs);
        r.setInputTokens(inTok);
        r.setOutputTokens(outTok);
        r.setEstimatedCostUsd(new BigDecimal(cost));
        r.setAttemptCount(1);
        return r;
    }

    private EvaluatorBreakdownRow breakdownRow(String type, long total, long passed, String avgScore) {
        EvaluatorBreakdownRow row = new EvaluatorBreakdownRow();
        row.setEvaluatorType(type);
        row.setTotalCount(total);
        row.setPassedCount(passed);
        row.setAvgScore(new BigDecimal(avgScore));
        return row;
    }
}
