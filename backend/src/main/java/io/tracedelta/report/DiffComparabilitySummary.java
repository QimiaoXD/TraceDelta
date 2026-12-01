package io.tracedelta.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvaluationConfigSnapshot;
import io.tracedelta.runner.EvalRunEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Comparability and fair-intersection metrics for a Regression Diff report.
 *
 * <p>Stored inside {@code eval_diff_report.summary_json} for new reports, and
 * derived safely for legacy reports created prior to comparability auditing.
 */
public record DiffComparabilitySummary(
        int alignedCases,
        int fairAlignedCases,
        int unfairCases,
        int baseOnlyCases,
        int candidateOnlyCases,
        BigDecimal pairedCoverageRatio,
        Boolean scoringConfigCompatible,
        String scoringCompatibilityReason,
        BigDecimal fairBasePassRate,
        BigDecimal fairCandidatePassRate,
        BigDecimal fairPassRateDelta,
        BigDecimal fairBaseAvgQualityScore,
        BigDecimal fairCandidateAvgQualityScore,
        BigDecimal fairAvgQualityScoreDelta,
        Integer fairFunctionalRegressions,
        Integer fairQualityRegressions,
        Integer fairPerformanceRegressions,
        Integer fairCostRegressions,
        Integer fairReliabilityRegressions) {

    public record ScoringCompatibility(Boolean compatible, String reason) {}

    public static BigDecimal computePairedCoverageRatio(
            int alignedCases, int fairAlignedCases, int baseOnlyCases, int candidateOnlyCases) {
        int unionTotal = Math.max(0, alignedCases) + Math.max(0, baseOnlyCases) + Math.max(0, candidateOnlyCases);
        if (unionTotal <= 0) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(Math.max(0, fairAlignedCases))
                .divide(BigDecimal.valueOf(unionTotal), 4, RoundingMode.HALF_UP);
    }

    public static ScoringCompatibility evaluateScoringCompatibility(
            EvalRunEntity baseRun, EvalRunEntity candRun, ObjectMapper objectMapper) {
        if (baseRun == null || candRun == null) {
            return new ScoringCompatibility(null, "基准或候选任务记录缺失，无法核验评分配置兼容性");
        }
        EvaluationConfigSnapshot baseCfg = parseEvalConfig(baseRun.getEvaluatorConfigSnapshotJson(), objectMapper);
        EvaluationConfigSnapshot candCfg = parseEvalConfig(candRun.getEvaluatorConfigSnapshotJson(), objectMapper);
        if (baseCfg == null || candCfg == null) {
            return new ScoringCompatibility(null, "缺少冻结的评分配置快照，无法核验评分配置兼容性");
        }

        List<String> diffs = new ArrayList<>();
        if (baseCfg.ruleEvalEnabled() != candCfg.ruleEvalEnabled()) {
            diffs.add("规则评分开关不一致（基准=" + baseCfg.ruleEvalEnabled() + "，候选=" + candCfg.ruleEvalEnabled() + "）");
        }
        if (baseCfg.llmJudgeEnabled() != candCfg.llmJudgeEnabled()) {
            diffs.add("LLM Judge 开关不一致（基准=" + baseCfg.llmJudgeEnabled() + "，候选=" + candCfg.llmJudgeEnabled() + "）");
        } else if (baseCfg.llmJudgeEnabled()) {
            if (!Objects.equals(norm(baseCfg.judgeModel()), norm(candCfg.judgeModel()))) {
                diffs.add("Judge 模型不一致（基准=" + baseCfg.judgeModel() + "，候选=" + candCfg.judgeModel() + "）");
            }
            if (baseCfg.effectivePassMinRawScore() != candCfg.effectivePassMinRawScore()) {
                diffs.add("Judge 通过阈值不一致（基准=" + baseCfg.effectivePassMinRawScore()
                        + "/5，候选=" + candCfg.effectivePassMinRawScore() + "/5）");
            }
            if (!Objects.equals(norm(baseCfg.judgePromptTemplate()), norm(candCfg.judgePromptTemplate()))) {
                diffs.add("Judge 评分提示词模板不一致");
            }
        }
        if (diffs.isEmpty()) {
            return new ScoringCompatibility(true, null);
        }
        return new ScoringCompatibility(false, "基准与候选评分配置不兼容：" + String.join("；", diffs));
    }

    public static DiffComparabilitySummary resolve(
            EvalDiffReportEntity diff,
            EvalRunEntity baseRun,
            EvalRunEntity candRun,
            ObjectMapper objectMapper) {
        int aligned = nz(diff.getAlignedCases());
        int fairAligned = nz(diff.getFairAlignedCases());
        int unfair = nz(diff.getUnfairCases());
        int baseOnly = nz(diff.getBaseOnlyCases());
        int candOnly = nz(diff.getCandidateOnlyCases());
        BigDecimal coverage = computePairedCoverageRatio(aligned, fairAligned, baseOnly, candOnly);

        Boolean scoringCompatible = null;
        String scoringReason = null;
        BigDecimal fairBasePass = null;
        BigDecimal fairCandPass = null;
        BigDecimal fairPassDelta = null;
        BigDecimal fairBaseQual = null;
        BigDecimal fairCandQual = null;
        BigDecimal fairQualDelta = null;
        Integer fairFuncReg = null;
        Integer fairQualReg = null;
        Integer fairPerfReg = null;
        Integer fairCostReg = null;
        Integer fairRelReg = null;
        boolean hasExplicitFairBlock = false;

        if (diff.getSummaryJson() != null && !diff.getSummaryJson().isBlank() && objectMapper != null) {
            try {
                JsonNode root = objectMapper.readTree(diff.getSummaryJson());
                if (root.has("pairedCoverageRatio") && !root.get("pairedCoverageRatio").isNull()) {
                    coverage = root.get("pairedCoverageRatio").decimalValue().setScale(4, RoundingMode.HALF_UP);
                }
                if (root.has("scoringConfigCompatible") && !root.get("scoringConfigCompatible").isNull()) {
                    scoringCompatible = root.get("scoringConfigCompatible").asBoolean();
                }
                if (root.has("scoringCompatibilityReason") && !root.get("scoringCompatibilityReason").isNull()) {
                    scoringReason = root.get("scoringCompatibilityReason").asText();
                }
                if (root.has("fairMetricsVersion")) {
                    hasExplicitFairBlock = true;
                    fairBasePass = decOrNull(root.get("fairBasePassRate"));
                    fairCandPass = decOrNull(root.get("fairCandidatePassRate"));
                    fairPassDelta = decOrNull(root.get("fairPassRateDelta"));
                    fairBaseQual = decOrNull(root.get("fairBaseAvgQualityScore"));
                    fairCandQual = decOrNull(root.get("fairCandidateAvgQualityScore"));
                    fairQualDelta = decOrNull(root.get("fairAvgQualityScoreDelta"));
                    fairFuncReg = intOrNull(root.get("fairFunctionalRegressions"));
                    fairQualReg = intOrNull(root.get("fairQualityRegressions"));
                    fairPerfReg = intOrNull(root.get("fairPerformanceRegressions"));
                    fairCostReg = intOrNull(root.get("fairCostRegressions"));
                    fairRelReg = intOrNull(root.get("fairReliabilityRegressions"));
                }
            } catch (Exception ignored) {
                // Fall back to safe legacy derivation below
            }
        }

        // Legacy report compatibility: if summary_json predates comparability fields,
        // derive scoring compatibility live from the referenced runs when available.
        if (scoringCompatible == null && (baseRun != null || candRun != null)) {
            ScoringCompatibility live = evaluateScoringCompatibility(baseRun, candRun, objectMapper);
            scoringCompatible = live.compatible();
            scoringReason = live.reason();
        }

        // Legacy report fallback for fair-intersection metrics:
        // Only equivalent to whole-run metrics when there are ZERO single-side cases and ZERO unfair cases.
        if (!hasExplicitFairBlock) {
            boolean legacyCompletelyFair = aligned > 0 && fairAligned == aligned && unfair == 0
                    && baseOnly == 0 && candOnly == 0;
            if (legacyCompletelyFair) {
                fairBasePass = diff.getBasePassRate();
                fairCandPass = diff.getCandidatePassRate();
                fairPassDelta = diff.getPassRateDelta();
                fairBaseQual = diff.getBaseAvgQualityScore();
                fairCandQual = diff.getCandidateAvgQualityScore();
                fairQualDelta = diff.getAvgQualityScoreDelta();
                fairFuncReg = diff.getFunctionalRegressions();
                fairQualReg = diff.getQualityRegressions();
                fairPerfReg = diff.getPerformanceRegressions();
                fairCostReg = diff.getCostRegressions();
                fairRelReg = diff.getReliabilityRegressions();
            }
        }

        return new DiffComparabilitySummary(
                aligned,
                fairAligned,
                unfair,
                baseOnly,
                candOnly,
                coverage,
                scoringCompatible,
                scoringReason,
                fairBasePass,
                fairCandPass,
                fairPassDelta,
                fairBaseQual,
                fairCandQual,
                fairQualDelta,
                fairFuncReg,
                fairQualReg,
                fairPerfReg,
                fairCostReg,
                fairRelReg);
    }

    private static EvaluationConfigSnapshot parseEvalConfig(String json, ObjectMapper objectMapper) {
        if (json == null || json.isBlank() || objectMapper == null) {
            // Historical M1-M3 runs defaulted to ruleEvalEnabled=true, llmJudgeEnabled=false
            return new EvaluationConfigSnapshot(true);
        }
        try {
            return objectMapper.readValue(json, EvaluationConfigSnapshot.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static BigDecimal decOrNull(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() ? null : n.decimalValue();
    }

    private static Integer intOrNull(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() ? null : n.asInt();
    }
}
