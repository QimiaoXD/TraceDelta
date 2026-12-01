package io.tracedelta.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvalScoreEntity;
import io.tracedelta.evaluator.EvaluatorBreakdownRow;
import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultStatus;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalScoreConclusion;
import io.tracedelta.trace.TraceSpanEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

@Component
public class RegressionDiffEngine {

    private final SpanDiagnosticAnalyzer diagnosticAnalyzer;
    private final ObjectMapper objectMapper;

    public RegressionDiffEngine(SpanDiagnosticAnalyzer diagnosticAnalyzer, ObjectMapper objectMapper) {
        this.diagnosticAnalyzer = diagnosticAnalyzer;
        this.objectMapper = objectMapper;
    }

    public DiffComputationResult compute(
            EvalRunEntity baseRun,
            EvalRunEntity candRun,
            List<EvalResultEntity> baseResults,
            List<EvalResultEntity> candResults,
            Map<Long, List<EvalScoreEntity>> baseScoresByResult,
            Map<Long, List<EvalScoreEntity>> candScoresByResult,
            Map<Long, List<TraceSpanEntity>> baseSpansByResult,
            Map<Long, List<TraceSpanEntity>> candSpansByResult,
            List<EvaluatorBreakdownRow> baseBreakdown,
            List<EvaluatorBreakdownRow> candBreakdown,
            DiffThresholds thresholds,
            String customName) {

        Map<String, EvalResultEntity> baseByKey = new LinkedHashMap<>();
        for (EvalResultEntity r : baseResults) {
            baseByKey.put(r.getCaseKey(), r);
        }
        Map<String, EvalResultEntity> candByKey = new LinkedHashMap<>();
        for (EvalResultEntity r : candResults) {
            candByKey.put(r.getCaseKey(), r);
        }

        Set<String> allKeys = new LinkedHashSet<>(baseByKey.keySet());
        allKeys.addAll(candByKey.keySet());

        int aligned = 0;
        int fairAligned = 0;
        int unfair = 0;
        int baseOnly = 0;
        int candOnly = 0;
        int funcReg = 0;
        int funcImp = 0;
        int qualReg = 0;
        int qualImp = 0;
        int perfReg = 0;
        int costReg = 0;
        int relReg = 0;
        int relImp = 0;

        int fairFuncReg = 0;
        int fairQualReg = 0;
        int fairPerfReg = 0;
        int fairCostReg = 0;
        int fairRelReg = 0;
        int fairBothScored = 0;
        int fairBasePassed = 0;
        int fairCandPassed = 0;
        BigDecimal fairBaseQualSum = BigDecimal.ZERO;
        BigDecimal fairCandQualSum = BigDecimal.ZERO;
        int fairBothQualityCount = 0;

        List<EvalDiffCaseEntity> diffCases = new ArrayList<>(allKeys.size());
        for (String key : allKeys) {
            EvalResultEntity b = baseByKey.get(key);
            EvalResultEntity c = candByKey.get(key);

            if (b != null && c != null) {
                aligned++;
                boolean fair = Objects.equals(b.getCaseHash(), c.getCaseHash());
                if (fair) {
                    fairAligned++;
                } else {
                    unfair++;
                }

                EvalDiffCaseEntity row = buildAlignedCase(
                        baseRun,
                        candRun,
                        b,
                        c,
                        fair,
                        baseScoresByResult.getOrDefault(b.getId(), List.of()),
                        candScoresByResult.getOrDefault(c.getId(), List.of()),
                        baseSpansByResult.getOrDefault(b.getId(), List.of()),
                        candSpansByResult.getOrDefault(c.getId(), List.of()),
                        thresholds);
                diffCases.add(row);

                if (Boolean.TRUE.equals(row.getFunctionalRegressed())) funcReg++;
                if (Boolean.TRUE.equals(row.getFunctionalImproved())) funcImp++;
                if (Boolean.TRUE.equals(row.getQualityRegressed())) qualReg++;
                if (Boolean.TRUE.equals(row.getQualityImproved())) qualImp++;
                if (Boolean.TRUE.equals(row.getPerformanceRegressed())) perfReg++;
                if (Boolean.TRUE.equals(row.getCostRegressed())) costReg++;
                if (Boolean.TRUE.equals(row.getReliabilityRegressed())) relReg++;
                if (Boolean.TRUE.equals(row.getReliabilityImproved())) relImp++;

                if (fair) {
                    if (Boolean.TRUE.equals(row.getFunctionalRegressed())) fairFuncReg++;
                    if (Boolean.TRUE.equals(row.getQualityRegressed())) fairQualReg++;
                    if (Boolean.TRUE.equals(row.getPerformanceRegressed())) fairPerfReg++;
                    if (Boolean.TRUE.equals(row.getCostRegressed())) fairCostReg++;
                    if (Boolean.TRUE.equals(row.getReliabilityRegressed())) fairRelReg++;

                    boolean baseScored = isScoredConclusion(b.getScoreConclusion());
                    boolean candScored = isScoredConclusion(c.getScoreConclusion());
                    if (baseScored && candScored) {
                        fairBothScored++;
                        if (EvalScoreConclusion.PASSED.name().equals(b.getScoreConclusion())) fairBasePassed++;
                        if (EvalScoreConclusion.PASSED.name().equals(c.getScoreConclusion())) fairCandPassed++;
                    }
                    if (b.getQualityScore() != null && c.getQualityScore() != null) {
                        fairBothQualityCount++;
                        fairBaseQualSum = fairBaseQualSum.add(b.getQualityScore());
                        fairCandQualSum = fairCandQualSum.add(c.getQualityScore());
                    }
                }
            } else if (b != null) {
                baseOnly++;
                diffCases.add(buildSingleSideCase(key, DiffAlignmentStatus.BASE_ONLY, b, null));
            } else {
                candOnly++;
                diffCases.add(buildSingleSideCase(key, DiffAlignmentStatus.CANDIDATE_ONLY, null, c));
            }
        }

        List<EvaluatorDeltaView> evaluatorDeltas = mergeEvaluatorDeltas(baseBreakdown, candBreakdown);

        EvalDiffReportEntity report = new EvalDiffReportEntity();
        String name = (customName != null && !customName.isBlank())
                ? customName.trim()
                : truncate(baseRun.getName() + " vs " + candRun.getName(), 160);
        report.setName(name);
        report.setBaseRunId(baseRun.getId());
        report.setCandidateRunId(candRun.getId());
        report.setBaseRunNameSnapshot(baseRun.getName());
        report.setCandidateRunNameSnapshot(candRun.getName());
        report.setThresholdsJson(writeJson(thresholds));
        report.setAlignedCases(aligned);
        report.setFairAlignedCases(fairAligned);
        report.setUnfairCases(unfair);
        report.setBaseOnlyCases(baseOnly);
        report.setCandidateOnlyCases(candOnly);
        report.setFunctionalRegressions(funcReg);
        report.setFunctionalImprovements(funcImp);
        report.setQualityRegressions(qualReg);
        report.setQualityImprovements(qualImp);
        report.setPerformanceRegressions(perfReg);
        report.setCostRegressions(costReg);
        report.setReliabilityRegressions(relReg);
        report.setReliabilityImprovements(relImp);

        report.setBasePassRate(baseRun.getPassRate());
        report.setCandidatePassRate(candRun.getPassRate());
        report.setPassRateDelta(subtractNullable(candRun.getPassRate(), baseRun.getPassRate()));

        report.setBaseAvgQualityScore(baseRun.getAvgQualityScore());
        report.setCandidateAvgQualityScore(candRun.getAvgQualityScore());
        report.setAvgQualityScoreDelta(subtractNullable(candRun.getAvgQualityScore(), baseRun.getAvgQualityScore()));

        report.setBaseAvgLatencyMs(baseRun.getAvgLatencyMs());
        report.setCandidateAvgLatencyMs(candRun.getAvgLatencyMs());
        report.setBaseP95LatencyMs(baseRun.getP95LatencyMs());
        report.setCandidateP95LatencyMs(candRun.getP95LatencyMs());

        long baseTotalTokens = nzLong(baseRun.getTotalInputTokens()) + nzLong(baseRun.getTotalOutputTokens());
        long candTotalTokens = nzLong(candRun.getTotalInputTokens()) + nzLong(candRun.getTotalOutputTokens());
        report.setBaseTotalTokens(baseTotalTokens);
        report.setCandidateTotalTokens(candTotalTokens);
        report.setBaseTotalCostUsd(nzDec(baseRun.getTotalCostUsd()));
        report.setCandidateTotalCostUsd(nzDec(candRun.getTotalCostUsd()));

        report.setBaseExecFailureRate(computeExecFailureRate(baseRun));
        report.setCandidateExecFailureRate(computeExecFailureRate(candRun));

        BigDecimal pairedCoverageRatio =
                DiffComparabilitySummary.computePairedCoverageRatio(aligned, fairAligned, baseOnly, candOnly);
        DiffComparabilitySummary.ScoringCompatibility scoringCompat =
                DiffComparabilitySummary.evaluateScoringCompatibility(baseRun, candRun, objectMapper);

        BigDecimal fairBasePassRate = fairBothScored > 0
                ? BigDecimal.valueOf(fairBasePassed).divide(BigDecimal.valueOf(fairBothScored), 4, RoundingMode.HALF_UP)
                : null;
        BigDecimal fairCandPassRate = fairBothScored > 0
                ? BigDecimal.valueOf(fairCandPassed).divide(BigDecimal.valueOf(fairBothScored), 4, RoundingMode.HALF_UP)
                : null;
        BigDecimal fairPassRateDelta = subtractNullable(fairCandPassRate, fairBasePassRate);

        BigDecimal fairBaseAvgQuality = fairBothQualityCount > 0
                ? fairBaseQualSum.divide(BigDecimal.valueOf(fairBothQualityCount), 4, RoundingMode.HALF_UP)
                : null;
        BigDecimal fairCandAvgQuality = fairBothQualityCount > 0
                ? fairCandQualSum.divide(BigDecimal.valueOf(fairBothQualityCount), 4, RoundingMode.HALF_UP)
                : null;
        BigDecimal fairAvgQualityDelta = subtractNullable(fairCandAvgQuality, fairBaseAvgQuality);

        Map<String, Object> summaryPayload = new LinkedHashMap<>();
        summaryPayload.put("evaluatorDeltas", evaluatorDeltas);
        summaryPayload.put("baseDatasetSnapshot",
                baseRun.getDatasetNameSnapshot() == null ? null : baseRun.getDatasetNameSnapshot() + " v" + baseRun.getDatasetVersionNo());
        summaryPayload.put("candidateDatasetSnapshot",
                candRun.getDatasetNameSnapshot() == null ? null : candRun.getDatasetNameSnapshot() + " v" + candRun.getDatasetVersionNo());
        summaryPayload.put("baseModelSnapshot", baseRun.getModelSnapshot());
        summaryPayload.put("candidateModelSnapshot", candRun.getModelSnapshot());
        summaryPayload.put("baseTraceIncomplete", Boolean.TRUE.equals(baseRun.getTraceIncomplete()));
        summaryPayload.put("candidateTraceIncomplete", Boolean.TRUE.equals(candRun.getTraceIncomplete()));
        summaryPayload.put("baseCostAccountingStatus", baseRun.getCostAccountingStatus());
        summaryPayload.put("candidateCostAccountingStatus", candRun.getCostAccountingStatus());
        summaryPayload.put("fairMetricsVersion", 1);
        summaryPayload.put("pairedCoverageRatio", pairedCoverageRatio);
        summaryPayload.put("scoringConfigCompatible", scoringCompat.compatible());
        summaryPayload.put("scoringCompatibilityReason", scoringCompat.reason());
        summaryPayload.put("fairBasePassRate", fairBasePassRate);
        summaryPayload.put("fairCandidatePassRate", fairCandPassRate);
        summaryPayload.put("fairPassRateDelta", fairPassRateDelta);
        summaryPayload.put("fairBaseAvgQualityScore", fairBaseAvgQuality);
        summaryPayload.put("fairCandidateAvgQualityScore", fairCandAvgQuality);
        summaryPayload.put("fairAvgQualityScoreDelta", fairAvgQualityDelta);
        summaryPayload.put("fairFunctionalRegressions", fairAligned > 0 ? fairFuncReg : null);
        summaryPayload.put("fairQualityRegressions", fairAligned > 0 ? fairQualReg : null);
        summaryPayload.put("fairPerformanceRegressions", fairAligned > 0 ? fairPerfReg : null);
        summaryPayload.put("fairCostRegressions", fairAligned > 0 ? fairCostReg : null);
        summaryPayload.put("fairReliabilityRegressions", fairAligned > 0 ? fairRelReg : null);
        report.setSummaryJson(writeJson(summaryPayload));
        report.setCreatedAt(LocalDateTime.now());

        return new DiffComputationResult(report, diffCases, evaluatorDeltas);
    }

    private EvalDiffCaseEntity buildAlignedCase(
            EvalRunEntity baseRun,
            EvalRunEntity candRun,
            EvalResultEntity b,
            EvalResultEntity c,
            boolean fair,
            List<EvalScoreEntity> bScores,
            List<EvalScoreEntity> cScores,
            List<TraceSpanEntity> bSpans,
            List<TraceSpanEntity> cSpans,
            DiffThresholds t) {
        EvalDiffCaseEntity row = new EvalDiffCaseEntity();
        row.setCaseKey(b.getCaseKey());
        row.setAlignmentStatus(DiffAlignmentStatus.ALIGNED.name());
        row.setFairComparison(fair);
        row.setBaseResultId(b.getId());
        row.setCandidateResultId(c.getId());
        row.setBaseTraceId(b.getTraceId());
        row.setCandidateTraceId(c.getTraceId());
        row.setBaseCaseHash(b.getCaseHash());
        row.setCandidateCaseHash(c.getCaseHash());
        row.setBaseStatus(b.getStatus());
        row.setCandidateStatus(c.getStatus());
        row.setBaseScoreConclusion(b.getScoreConclusion());
        row.setCandidateScoreConclusion(c.getScoreConclusion());
        row.setBaseQualityScore(b.getQualityScore());
        row.setCandidateQualityScore(c.getQualityScore());

        BigDecimal qualityDelta = subtractNullable(c.getQualityScore(), b.getQualityScore());
        row.setQualityDelta(qualityDelta);

        boolean baseExecOk = EvalResultStatus.EXEC_SUCCEEDED.name().equals(b.getStatus());
        boolean candExecOk = EvalResultStatus.EXEC_SUCCEEDED.name().equals(c.getStatus());

        // 1. Functional (strictly scoring conclusion: PASSED <-> FAILED)
        boolean funcReg = EvalScoreConclusion.PASSED.name().equals(b.getScoreConclusion())
                && EvalScoreConclusion.FAILED.name().equals(c.getScoreConclusion());
        boolean funcImp = EvalScoreConclusion.FAILED.name().equals(b.getScoreConclusion())
                && EvalScoreConclusion.PASSED.name().equals(c.getScoreConclusion());

        // 2. Quality (per-case quality score drop >= threshold)
        boolean qualReg = qualityDelta != null
                && qualityDelta.negate().compareTo(t.qualityDropThreshold()) >= 0;
        boolean qualImp = qualityDelta != null
                && qualityDelta.compareTo(t.qualityDropThreshold()) >= 0;

        // 3. Performance (latency ratio & min delta; zero-base safe)
        Long bLat = b.getLatencyMs();
        Long cLat = c.getLatencyMs();
        row.setBaseLatencyMs(bLat);
        row.setCandidateLatencyMs(cLat);
        BigDecimal latRatio = null;
        boolean perfReg = false;
        if (baseExecOk && candExecOk && bLat != null && cLat != null) {
            long latDelta = cLat - bLat;
            if (bLat > 0L) {
                latRatio = BigDecimal.valueOf(cLat).divide(BigDecimal.valueOf(bLat), 4, RoundingMode.HALF_UP);
                perfReg = latDelta >= t.latencyMinDeltaMs()
                        && latRatio.compareTo(t.latencyRatioThreshold()) >= 0;
            } else {
                // Zero-base safety: avoid division by zero; trigger if candidate exceeds min delta
                perfReg = latDelta >= t.latencyMinDeltaMs() && cLat > 0L;
            }
        }
        row.setLatencyRatio(latRatio);

        // 4. Cost (Token OR USD growth exceeding ratio + min delta; zero-base safe)
        int bTok = nzInt(b.getInputTokens()) + nzInt(b.getOutputTokens());
        int cTok = nzInt(c.getInputTokens()) + nzInt(c.getOutputTokens());
        BigDecimal bCost = nzDec(b.getEstimatedCostUsd());
        BigDecimal cCost = nzDec(c.getEstimatedCostUsd());
        row.setBaseTokens(bTok);
        row.setCandidateTokens(cTok);
        row.setBaseCostUsd(bCost);
        row.setCandidateCostUsd(cCost);

        BigDecimal tokRatio = null;
        BigDecimal costRatio = null;
        boolean tokReg = false;
        boolean usdReg = false;
        if (baseExecOk && candExecOk) {
            int tokDelta = cTok - bTok;
            if (bTok > 0) {
                tokRatio = BigDecimal.valueOf(cTok).divide(BigDecimal.valueOf(bTok), 4, RoundingMode.HALF_UP);
                tokReg = tokDelta >= t.tokenMinDelta() && tokRatio.compareTo(t.tokenRatioThreshold()) >= 0;
            } else {
                tokReg = tokDelta >= t.tokenMinDelta() && cTok > 0;
            }

            boolean costComparable = !CostAccountingStatus.UNKNOWN.name().equals(b.getCostStatus())
                    && !CostAccountingStatus.UNKNOWN.name().equals(c.getCostStatus());
            if (costComparable) {
                BigDecimal costDelta = cCost.subtract(bCost);
                if (bCost.compareTo(BigDecimal.ZERO) > 0) {
                    costRatio = cCost.divide(bCost, 4, RoundingMode.HALF_UP);
                    usdReg = costDelta.compareTo(t.costMinDeltaUsd()) >= 0
                            && costRatio.compareTo(t.costRatioThreshold()) >= 0;
                } else {
                    usdReg = costDelta.compareTo(t.costMinDeltaUsd()) >= 0 && cCost.compareTo(BigDecimal.ZERO) > 0;
                }
            }
        }
        row.setTokenRatio(tokRatio);
        row.setCostRatio(costRatio);
        boolean costReg = tokReg || usdReg;

        // 5. Reliability (execution status only)
        boolean baseUnreliable = isExecUnreliable(b.getStatus());
        boolean candUnreliable = isExecUnreliable(c.getStatus());
        boolean relReg = baseExecOk && candUnreliable;
        boolean relImp = baseUnreliable && candExecOk;

        List<String> regDims = new ArrayList<>();
        if (funcReg) regDims.add(RegressionDimension.FUNCTIONAL.name());
        if (qualReg) regDims.add(RegressionDimension.QUALITY.name());
        if (perfReg) regDims.add(RegressionDimension.PERFORMANCE.name());
        if (costReg) regDims.add(RegressionDimension.COST.name());
        if (relReg) regDims.add(RegressionDimension.RELIABILITY.name());

        row.setFunctionalRegressed(funcReg);
        row.setFunctionalImproved(funcImp);
        row.setQualityRegressed(qualReg);
        row.setQualityImproved(qualImp);
        row.setPerformanceRegressed(perfReg);
        row.setCostRegressed(costReg);
        row.setReliabilityRegressed(relReg);
        row.setReliabilityImproved(relImp);
        row.setAnyRegressed(!regDims.isEmpty());
        row.setRegressedDimensionsJson(writeJson(regDims));

        CaseDiagnostics diag = diagnosticAnalyzer.analyze(
                baseRun, candRun, b, c, bScores, cScores, bSpans, cSpans, fair);
        row.setDiagnosticsJson(writeJson(diag));
        return row;
    }

    private EvalDiffCaseEntity buildSingleSideCase(
            String key, DiffAlignmentStatus status, EvalResultEntity b, EvalResultEntity c) {
        EvalDiffCaseEntity row = new EvalDiffCaseEntity();
        row.setCaseKey(key);
        row.setAlignmentStatus(status.name());
        row.setFairComparison(true);
        if (b != null) {
            row.setBaseResultId(b.getId());
            row.setBaseTraceId(b.getTraceId());
            row.setBaseCaseHash(b.getCaseHash());
            row.setBaseStatus(b.getStatus());
            row.setBaseScoreConclusion(b.getScoreConclusion());
            row.setBaseQualityScore(b.getQualityScore());
            row.setBaseLatencyMs(b.getLatencyMs());
            row.setBaseTokens(nzInt(b.getInputTokens()) + nzInt(b.getOutputTokens()));
            row.setBaseCostUsd(nzDec(b.getEstimatedCostUsd()));
        }
        if (c != null) {
            row.setCandidateResultId(c.getId());
            row.setCandidateTraceId(c.getTraceId());
            row.setCandidateCaseHash(c.getCaseHash());
            row.setCandidateStatus(c.getStatus());
            row.setCandidateScoreConclusion(c.getScoreConclusion());
            row.setCandidateQualityScore(c.getQualityScore());
            row.setCandidateLatencyMs(c.getLatencyMs());
            row.setCandidateTokens(nzInt(c.getInputTokens()) + nzInt(c.getOutputTokens()));
            row.setCandidateCostUsd(nzDec(c.getEstimatedCostUsd()));
        }
        row.setFunctionalRegressed(false);
        row.setFunctionalImproved(false);
        row.setQualityRegressed(false);
        row.setQualityImproved(false);
        row.setPerformanceRegressed(false);
        row.setCostRegressed(false);
        row.setReliabilityRegressed(false);
        row.setReliabilityImproved(false);
        row.setAnyRegressed(false);
        row.setRegressedDimensionsJson("[]");
        row.setDiagnosticsJson(writeJson(CaseDiagnostics.empty()));
        return row;
    }

    private List<EvaluatorDeltaView> mergeEvaluatorDeltas(
            List<EvaluatorBreakdownRow> baseRows, List<EvaluatorBreakdownRow> candRows) {
        Map<String, EvaluatorBreakdownRow> baseMap = new LinkedHashMap<>();
        for (EvaluatorBreakdownRow r : baseRows) {
            baseMap.put(r.getEvaluatorType(), r);
        }
        Map<String, EvaluatorBreakdownRow> candMap = new LinkedHashMap<>();
        for (EvaluatorBreakdownRow r : candRows) {
            candMap.put(r.getEvaluatorType(), r);
        }
        Set<String> allTypes = new TreeSet<>(baseMap.keySet());
        allTypes.addAll(candMap.keySet());

        List<EvaluatorDeltaView> list = new ArrayList<>(allTypes.size());
        for (String type : allTypes) {
            EvaluatorBreakdownRow b = baseMap.get(type);
            EvaluatorBreakdownRow c = candMap.get(type);
            long bTotal = b == null || b.getTotalCount() == null ? 0L : b.getTotalCount();
            long bPassed = b == null || b.getPassedCount() == null ? 0L : b.getPassedCount();
            long cTotal = c == null || c.getTotalCount() == null ? 0L : c.getTotalCount();
            long cPassed = c == null || c.getPassedCount() == null ? 0L : c.getPassedCount();
            BigDecimal bRate = bTotal > 0L
                    ? BigDecimal.valueOf(bPassed).divide(BigDecimal.valueOf(bTotal), 4, RoundingMode.HALF_UP)
                    : null;
            BigDecimal cRate = cTotal > 0L
                    ? BigDecimal.valueOf(cPassed).divide(BigDecimal.valueOf(cTotal), 4, RoundingMode.HALF_UP)
                    : null;
            list.add(new EvaluatorDeltaView(
                    type, bTotal, bPassed, bRate, cTotal, cPassed, cRate, subtractNullable(cRate, bRate)));
        }
        return list;
    }

    private static BigDecimal computeExecFailureRate(EvalRunEntity run) {
        int total = run.getTotalCases() == null ? 0 : run.getTotalCases();
        if (total <= 0) {
            return null;
        }
        int bad = nzInt(run.getFailedCases()) + nzInt(run.getSkippedCases());
        return BigDecimal.valueOf(bad).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP);
    }

    private static boolean isExecUnreliable(String status) {
        return EvalResultStatus.EXEC_FAILED.name().equals(status)
                || EvalResultStatus.SKIPPED.name().equals(status);
    }

    private static boolean isScoredConclusion(String conclusion) {
        return EvalScoreConclusion.PASSED.name().equals(conclusion)
                || EvalScoreConclusion.FAILED.name().equals(conclusion);
    }

    private static BigDecimal subtractNullable(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return null;
        }
        return a.subtract(b).setScale(4, RoundingMode.HALF_UP);
    }

    private static int nzInt(Integer v) {
        return v == null ? 0 : v;
    }

    private static long nzLong(Long v) {
        return v == null ? 0L : v;
    }

    private static BigDecimal nzDec(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize diff JSON", ex);
        }
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
