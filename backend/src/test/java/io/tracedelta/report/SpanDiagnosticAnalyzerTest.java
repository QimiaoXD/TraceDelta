package io.tracedelta.report;

import static org.assertj.core.api.Assertions.assertThat;

import io.tracedelta.evaluator.EvalScoreEntity;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultStatus;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalScoreConclusion;
import io.tracedelta.trace.SpanKind;
import io.tracedelta.trace.SpanStatus;
import io.tracedelta.trace.TraceSpanEntity;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SpanDiagnosticAnalyzerTest {

    private SpanDiagnosticAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new SpanDiagnosticAnalyzer();
    }

    @Test
    void identifiesFirstNewlyFailedAssertionAndOutputTruncation() {
        EvalRunEntity baseRun = run(false);
        EvalRunEntity candRun = run(false);
        EvalResultEntity base = result(1L, "k1", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED,
                "{\"answer\":\"hello world long valid json\"}", 40L, 20, 30, 1);
        EvalResultEntity cand = result(2L, "k1", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.FAILED,
                "{\"answer\": \"", 45L, 20, 5, 1);

        List<EvalScoreEntity> baseScores = List.of(
                score("json_valid", 0, true, "ok"),
                score("contains", 1, true, "ok"));
        List<EvalScoreEntity> candScores = List.of(
                score("json_valid", 0, false, "Invalid JSON output: Unexpected EOF"),
                score("contains", 1, false, "Missing substring"));

        CaseDiagnostics diag = analyzer.analyze(
                baseRun, candRun, base, cand, baseScores, candScores, List.of(), List.of(), true);

        assertThat(diag.primaryStep()).isEqualTo("EVALUATOR");
        assertThat(diag.clues()).anyMatch(c ->
                "FIRST_FAILED_ASSERTION".equals(c.code())
                        && c.summary().contains("json_valid"));
        assertThat(diag.clues()).anyMatch(c -> "OUTPUT_LENGTH_DELTA".equals(c.code()));
    }

    @Test
    void identifiesLargestLatencyBottleneckSpanAndTokenGrowth() {
        EvalRunEntity baseRun = run(false);
        EvalRunEntity candRun = run(false);
        EvalResultEntity base = result(1L, "k2", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED,
                "short", 50L, 30, 20, 1);
        EvalResultEntity cand = result(2L, "k2", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED,
                "short", 420L, 60, 120, 1);

        List<TraceSpanEntity> baseSpans = List.of(
                span(SpanKind.PROMPT_RENDER, SpanStatus.OK, 5L, 1, null, null),
                span(SpanKind.LLM_CALL, SpanStatus.OK, 40L, 1, null, null));
        List<TraceSpanEntity> candSpans = List.of(
                span(SpanKind.PROMPT_RENDER, SpanStatus.OK, 8L, 1, null, null),
                span(SpanKind.LLM_CALL, SpanStatus.OK, 400L, 1, null, null));

        CaseDiagnostics diag = analyzer.analyze(
                baseRun, candRun, base, cand, List.of(), List.of(), baseSpans, candSpans, true);

        assertThat(diag.primaryStep()).isEqualTo("LLM_CALL");
        assertThat(diag.clues()).anyMatch(c ->
                "SPAN_LATENCY_DELTA".equals(c.code()) && "LLM_CALL".equals(c.spanKind()));
        assertThat(diag.clues()).anyMatch(c -> "TOKEN_GROWTH".equals(c.code()));
    }

    @Test
    void identifiesExecutionErrorRetryAmplificationFairnessAndIncompleteTrace() {
        EvalRunEntity baseRun = run(false);
        EvalRunEntity candRun = run(true);
        EvalResultEntity base = result(1L, "k3", EvalResultStatus.EXEC_SUCCEEDED, EvalScoreConclusion.PASSED,
                "ok", 30L, 10, 10, 1);
        EvalResultEntity cand = result(2L, "k3", EvalResultStatus.EXEC_FAILED, EvalScoreConclusion.UNSCORED,
                null, null, 0, 0, 3);
        cand.setErrorType("TIMEOUT");
        cand.setErrorMessage("Request timed out after 10000ms");

        List<TraceSpanEntity> candSpans = List.of(
                span(SpanKind.HTTP_CALL, SpanStatus.ERROR, 10000L, 3, "TIMEOUT", "Request timed out"));

        CaseDiagnostics diag = analyzer.analyze(
                baseRun, candRun, base, cand, List.of(), List.of(), List.of(), candSpans, false);

        assertThat(diag.primaryStep()).isEqualTo("HTTP_CALL");
        assertThat(diag.clues()).anyMatch(c -> "EXEC_ERROR".equals(c.code()) && "HIGH".equals(c.severity()));
        assertThat(diag.clues()).anyMatch(c -> "RETRY_AMPLIFICATION".equals(c.code()));
        assertThat(diag.clues()).anyMatch(c -> "CASE_HASH_CHANGED".equals(c.code()));
        assertThat(diag.clues()).anyMatch(c -> "TRACE_INCOMPLETE".equals(c.code()));
    }

    private EvalRunEntity run(boolean traceIncomplete) {
        EvalRunEntity r = new EvalRunEntity();
        r.setTraceIncomplete(traceIncomplete);
        return r;
    }

    private EvalResultEntity result(
            long id, String key, EvalResultStatus status, EvalScoreConclusion conclusion,
            String output, Long latencyMs, int inTok, int outTok, int attempts) {
        EvalResultEntity r = new EvalResultEntity();
        r.setId(id);
        r.setCaseKey(key);
        r.setStatus(status.name());
        r.setScoreConclusion(conclusion.name());
        r.setOutputText(output);
        r.setLatencyMs(latencyMs);
        r.setInputTokens(inTok);
        r.setOutputTokens(outTok);
        r.setEstimatedCostUsd(BigDecimal.ZERO);
        r.setAttemptCount(attempts);
        return r;
    }

    private EvalScoreEntity score(String type, int idx, boolean passed, String reason) {
        EvalScoreEntity s = new EvalScoreEntity();
        s.setEvaluatorType(type);
        s.setAssertionIndex(idx);
        s.setPassed(passed);
        s.setScore(passed ? BigDecimal.ONE : BigDecimal.ZERO);
        s.setReason(reason);
        return s;
    }

    private TraceSpanEntity span(
            SpanKind kind, SpanStatus status, long durationMs, int attemptNo, String errType, String errMsg) {
        TraceSpanEntity s = new TraceSpanEntity();
        s.setSpanKind(kind.name());
        s.setStatus(status.name());
        s.setDurationMs(durationMs);
        s.setAttemptNo(attemptNo);
        s.setErrorType(errType);
        s.setErrorMessage(errMsg);
        return s;
    }
}
