package io.tracedelta.report;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.evaluator.EvalScoreEntity;
import io.tracedelta.evaluator.EvalScoreMapper;
import io.tracedelta.evaluator.EvaluatorBreakdownRow;
import io.tracedelta.gate.GateResultMapper;
import io.tracedelta.gate.GateRuleEntity;
import io.tracedelta.gate.GateRuleMapper;
import io.tracedelta.gate.GateScope;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultMapper;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalRunMapper;
import io.tracedelta.runner.EvalRunStatus;
import io.tracedelta.trace.TraceSpanEntity;
import io.tracedelta.trace.TraceSpanMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DiffService {

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<EvaluatorDeltaView>> EVALUATOR_DELTA_LIST_TYPE = new TypeReference<>() {};

    private final EvalRunMapper runMapper;
    private final EvalResultMapper resultMapper;
    private final EvalScoreMapper scoreMapper;
    private final TraceSpanMapper traceSpanMapper;
    private final EvalDiffReportMapper diffReportMapper;
    private final EvalDiffCaseMapper diffCaseMapper;
    private final GateRuleMapper gateRuleMapper;
    private final GateResultMapper gateResultMapper;
    private final DiffProperties diffProperties;
    private final RegressionDiffEngine diffEngine;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public DiffService(
            EvalRunMapper runMapper,
            EvalResultMapper resultMapper,
            EvalScoreMapper scoreMapper,
            TraceSpanMapper traceSpanMapper,
            EvalDiffReportMapper diffReportMapper,
            EvalDiffCaseMapper diffCaseMapper,
            GateRuleMapper gateRuleMapper,
            GateResultMapper gateResultMapper,
            DiffProperties diffProperties,
            RegressionDiffEngine diffEngine,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher) {
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.scoreMapper = scoreMapper;
        this.traceSpanMapper = traceSpanMapper;
        this.diffReportMapper = diffReportMapper;
        this.diffCaseMapper = diffCaseMapper;
        this.gateRuleMapper = gateRuleMapper;
        this.gateResultMapper = gateResultMapper;
        this.diffProperties = diffProperties;
        this.diffEngine = diffEngine;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    public DiffReportDetailView createDiff(CreateDiffRequest request) {
        if (request == null || request.baseRunId() == null || request.candidateRunId() == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "必须指定 baseRunId 与 candidateRunId");
        }
        if (request.baseRunId().equals(request.candidateRunId())) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "基准任务与候选任务不能为同一条评测任务");
        }

        EvalRunEntity baseRun = getRunOrThrow(request.baseRunId(), "基准评测任务");
        EvalRunEntity candRun = getRunOrThrow(request.candidateRunId(), "候选评测任务");

        if (!EvalRunStatus.valueOf(baseRun.getStatus()).isTerminal()) {
            throw new BizException(ErrorCode.INVALID_STATE, "基准任务尚未结束，无法发起回归对比: " + baseRun.getStatus());
        }
        if (!EvalRunStatus.valueOf(candRun.getStatus()).isTerminal()) {
            throw new BizException(ErrorCode.INVALID_STATE, "候选任务尚未结束，无法发起回归对比: " + candRun.getStatus());
        }

        DiffThresholds thresholds = validateThresholds(DiffThresholds.merge(request.thresholds(), diffProperties));
        if (request.gateRuleId() != null) {
            GateRuleEntity rule = gateRuleMapper.selectById(request.gateRuleId());
            if (rule == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "门禁规则不存在: " + request.gateRuleId());
            }
            if (!GateScope.DIFF.name().equals(rule.getScope())) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "所选门禁规则作用域必须为 DIFF");
            }
        }

        List<EvalResultEntity> baseResults = loadResults(baseRun.getId());
        List<EvalResultEntity> candResults = loadResults(candRun.getId());
        Map<Long, List<EvalScoreEntity>> baseScores = groupScoresByResult(scoreMapper.findByRunIdOrdered(baseRun.getId()));
        Map<Long, List<EvalScoreEntity>> candScores = groupScoresByResult(scoreMapper.findByRunIdOrdered(candRun.getId()));
        Map<Long, List<TraceSpanEntity>> baseSpans = groupSpansByResult(loadSpans(baseRun.getId()));
        Map<Long, List<TraceSpanEntity>> candSpans = groupSpansByResult(loadSpans(candRun.getId()));
        List<EvaluatorBreakdownRow> baseBreakdown = scoreMapper.aggregateByEvaluatorType(baseRun.getId());
        List<EvaluatorBreakdownRow> candBreakdown = scoreMapper.aggregateByEvaluatorType(candRun.getId());

        DiffComputationResult computed = diffEngine.compute(
                baseRun,
                candRun,
                baseResults,
                candResults,
                baseScores,
                candScores,
                baseSpans,
                candSpans,
                baseBreakdown,
                candBreakdown,
                thresholds,
                request.name());

        EvalDiffReportEntity saved = transactionTemplate.execute(status -> {
            diffReportMapper.insert(computed.report());
            Long diffId = computed.report().getId();
            for (EvalDiffCaseEntity c : computed.cases()) {
                c.setDiffId(diffId);
                diffCaseMapper.insert(c);
            }
            return computed.report();
        });

        if (request.gateRuleId() != null && saved != null && eventPublisher != null) {
            eventPublisher.publishEvent(new EvalDiffCreatedEvent(saved.getId(), request.gateRuleId()));
        }

        return toDetailView(saved);
    }

    public List<DiffReportSummaryView> listDiffs() {
        return diffReportMapper.selectList(
                        new LambdaQueryWrapper<EvalDiffReportEntity>().orderByDesc(EvalDiffReportEntity::getId))
                .stream()
                .map(e -> DiffReportSummaryView.fromEntity(
                        e, DiffComparabilitySummary.resolve(e, null, null, objectMapper)))
                .toList();
    }

    public DiffReportDetailView getDiffDetail(Long diffId) {
        return toDetailView(getDiffOrThrow(diffId));
    }

    public List<DiffCaseView> listCases(
            Long diffId,
            RegressionDimension dimension,
            Boolean onlyRegressed,
            DiffAlignmentStatus alignment,
            Boolean fairOnly,
            String queryText) {
        getDiffOrThrow(diffId);
        LambdaQueryWrapper<EvalDiffCaseEntity> wrapper = new LambdaQueryWrapper<EvalDiffCaseEntity>()
                .eq(EvalDiffCaseEntity::getDiffId, diffId);

        if (Boolean.TRUE.equals(onlyRegressed)) {
            wrapper.eq(EvalDiffCaseEntity::getAnyRegressed, true);
        }
        if (alignment != null) {
            wrapper.eq(EvalDiffCaseEntity::getAlignmentStatus, alignment.name());
        }
        if (Boolean.TRUE.equals(fairOnly)) {
            wrapper.eq(EvalDiffCaseEntity::getFairComparison, true);
        } else if (Boolean.FALSE.equals(fairOnly)) {
            wrapper.eq(EvalDiffCaseEntity::getFairComparison, false);
        }
        if (dimension != null) {
            switch (dimension) {
                case FUNCTIONAL -> wrapper.eq(EvalDiffCaseEntity::getFunctionalRegressed, true);
                case QUALITY -> wrapper.eq(EvalDiffCaseEntity::getQualityRegressed, true);
                case PERFORMANCE -> wrapper.eq(EvalDiffCaseEntity::getPerformanceRegressed, true);
                case COST -> wrapper.eq(EvalDiffCaseEntity::getCostRegressed, true);
                case RELIABILITY -> wrapper.eq(EvalDiffCaseEntity::getReliabilityRegressed, true);
            }
        }
        if (queryText != null && !queryText.isBlank()) {
            wrapper.like(EvalDiffCaseEntity::getCaseKey, queryText.trim());
        }

        wrapper.orderByDesc(EvalDiffCaseEntity::getAnyRegressed)
                .orderByAsc(EvalDiffCaseEntity::getId);

        return diffCaseMapper.selectList(wrapper).stream()
                .map(this::toCaseView)
                .toList();
    }

    public void deleteDiff(Long diffId) {
        transactionTemplate.executeWithoutResult(status -> {
            getDiffOrThrow(diffId);
            gateResultMapper.deleteByScopeAndTarget(GateScope.DIFF.name(), diffId);
            diffCaseMapper.deleteByDiffId(diffId);
            diffReportMapper.deleteById(diffId);
        });
    }

    private EvalRunEntity getRunOrThrow(Long runId, String label) {
        EvalRunEntity run = runMapper.selectById(runId);
        if (run == null) {
            throw new BizException(ErrorCode.NOT_FOUND, label + "不存在: " + runId);
        }
        return run;
    }

    private EvalDiffReportEntity getDiffOrThrow(Long diffId) {
        EvalDiffReportEntity report = diffReportMapper.selectById(diffId);
        if (report == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "回归对比报告不存在: " + diffId);
        }
        return report;
    }

    private List<EvalResultEntity> loadResults(Long runId) {
        return resultMapper.selectList(new LambdaQueryWrapper<EvalResultEntity>()
                .eq(EvalResultEntity::getRunId, runId)
                .orderByAsc(EvalResultEntity::getId));
    }

    private List<TraceSpanEntity> loadSpans(Long runId) {
        return traceSpanMapper.selectList(new LambdaQueryWrapper<TraceSpanEntity>()
                .eq(TraceSpanEntity::getRunId, runId)
                .orderByAsc(TraceSpanEntity::getStartTimeMs)
                .orderByAsc(TraceSpanEntity::getId));
    }

    private Map<Long, List<EvalScoreEntity>> groupScoresByResult(List<EvalScoreEntity> scores) {
        Map<Long, List<EvalScoreEntity>> map = new LinkedHashMap<>();
        for (EvalScoreEntity s : scores) {
            map.computeIfAbsent(s.getEvalResultId(), k -> new ArrayList<>()).add(s);
        }
        return map;
    }

    private Map<Long, List<TraceSpanEntity>> groupSpansByResult(List<TraceSpanEntity> spans) {
        Map<Long, List<TraceSpanEntity>> map = new LinkedHashMap<>();
        for (TraceSpanEntity s : spans) {
            map.computeIfAbsent(s.getEvalResultId(), k -> new ArrayList<>()).add(s);
        }
        return map;
    }

    private DiffThresholds validateThresholds(DiffThresholds t) {
        if (t.qualityDropThreshold().signum() <= 0 || t.qualityDropThreshold().doubleValue() > 1.0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "qualityDropThreshold 必须在 (0, 1] 之间");
        }
        if (t.latencyRatioThreshold().doubleValue() < 1.0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "latencyRatioThreshold 必须大于等于 1.0");
        }
        if (t.latencyMinDeltaMs() < 0L) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "latencyMinDeltaMs 不能为负数");
        }
        if (t.tokenRatioThreshold().doubleValue() < 1.0 || t.tokenMinDelta() < 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "Token 阈值参数非法");
        }
        if (t.costRatioThreshold().doubleValue() < 1.0 || t.costMinDeltaUsd().signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "费用阈值参数非法");
        }
        return t;
    }

    private DiffReportDetailView toDetailView(EvalDiffReportEntity e) {
        DiffThresholds thresholds = parseQuietly(e.getThresholdsJson(), DiffThresholds.class,
                DiffThresholds.fromProperties(diffProperties));
        String baseDataset = null;
        String candDataset = null;
        String baseModel = null;
        String candModel = null;
        boolean baseTraceInc = false;
        boolean candTraceInc = false;
        List<EvaluatorDeltaView> deltas = List.of();
        if (e.getSummaryJson() != null && !e.getSummaryJson().isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(e.getSummaryJson());
                baseDataset = textOrNull(root.get("baseDatasetSnapshot"));
                candDataset = textOrNull(root.get("candidateDatasetSnapshot"));
                baseModel = textOrNull(root.get("baseModelSnapshot"));
                candModel = textOrNull(root.get("candidateModelSnapshot"));
                baseTraceInc = root.path("baseTraceIncomplete").asBoolean(false);
                candTraceInc = root.path("candidateTraceIncomplete").asBoolean(false);
                if (root.has("evaluatorDeltas") && root.get("evaluatorDeltas").isArray()) {
                    deltas = objectMapper.convertValue(root.get("evaluatorDeltas"), EVALUATOR_DELTA_LIST_TYPE);
                }
            } catch (Exception ignored) {
                // fall back to safe defaults
            }
        }
        EvalRunEntity baseRun = e.getBaseRunId() == null ? null : runMapper.selectById(e.getBaseRunId());
        EvalRunEntity candRun = e.getCandidateRunId() == null ? null : runMapper.selectById(e.getCandidateRunId());
        DiffComparabilitySummary comp = DiffComparabilitySummary.resolve(e, baseRun, candRun, objectMapper);

        return new DiffReportDetailView(
                e.getId(),
                e.getName(),
                e.getBaseRunId(),
                e.getCandidateRunId(),
                e.getBaseRunNameSnapshot(),
                e.getCandidateRunNameSnapshot(),
                baseDataset,
                candDataset,
                baseModel,
                candModel,
                baseTraceInc,
                candTraceInc,
                thresholds,
                e.getAlignedCases(),
                e.getFairAlignedCases(),
                e.getUnfairCases(),
                e.getBaseOnlyCases(),
                e.getCandidateOnlyCases(),
                e.getFunctionalRegressions(),
                e.getFunctionalImprovements(),
                e.getQualityRegressions(),
                e.getQualityImprovements(),
                e.getPerformanceRegressions(),
                e.getCostRegressions(),
                e.getReliabilityRegressions(),
                e.getReliabilityImprovements(),
                e.getBasePassRate(),
                e.getCandidatePassRate(),
                e.getPassRateDelta(),
                e.getBaseAvgQualityScore(),
                e.getCandidateAvgQualityScore(),
                e.getAvgQualityScoreDelta(),
                e.getBaseAvgLatencyMs(),
                e.getCandidateAvgLatencyMs(),
                e.getBaseP95LatencyMs(),
                e.getCandidateP95LatencyMs(),
                e.getBaseTotalTokens(),
                e.getCandidateTotalTokens(),
                e.getBaseTotalCostUsd(),
                e.getCandidateTotalCostUsd(),
                e.getBaseExecFailureRate(),
                e.getCandidateExecFailureRate(),
                deltas,
                comp.pairedCoverageRatio(),
                comp.scoringConfigCompatible(),
                comp.scoringCompatibilityReason(),
                comp.fairBasePassRate(),
                comp.fairCandidatePassRate(),
                comp.fairPassRateDelta(),
                comp.fairBaseAvgQualityScore(),
                comp.fairCandidateAvgQualityScore(),
                comp.fairAvgQualityScoreDelta(),
                comp.fairFunctionalRegressions(),
                comp.fairQualityRegressions(),
                comp.fairPerformanceRegressions(),
                comp.fairCostRegressions(),
                comp.fairReliabilityRegressions(),
                e.getCreatedAt());
    }

    private DiffCaseView toCaseView(EvalDiffCaseEntity c) {
        List<String> dims = List.of();
        if (c.getRegressedDimensionsJson() != null && !c.getRegressedDimensionsJson().isBlank()) {
            try {
                dims = objectMapper.readValue(c.getRegressedDimensionsJson(), STRING_LIST_TYPE);
            } catch (Exception ignored) {
                dims = List.of();
            }
        }
        CaseDiagnostics diag = parseQuietly(c.getDiagnosticsJson(), CaseDiagnostics.class, CaseDiagnostics.empty());
        return new DiffCaseView(
                c.getId(),
                c.getDiffId(),
                c.getCaseKey(),
                c.getAlignmentStatus(),
                c.getFairComparison(),
                c.getBaseResultId(),
                c.getCandidateResultId(),
                c.getBaseTraceId(),
                c.getCandidateTraceId(),
                c.getBaseCaseHash(),
                c.getCandidateCaseHash(),
                c.getBaseStatus(),
                c.getCandidateStatus(),
                c.getBaseScoreConclusion(),
                c.getCandidateScoreConclusion(),
                c.getBaseQualityScore(),
                c.getCandidateQualityScore(),
                c.getQualityDelta(),
                c.getBaseLatencyMs(),
                c.getCandidateLatencyMs(),
                c.getLatencyRatio(),
                c.getBaseTokens(),
                c.getCandidateTokens(),
                c.getTokenRatio(),
                c.getBaseCostUsd(),
                c.getCandidateCostUsd(),
                c.getCostRatio(),
                c.getFunctionalRegressed(),
                c.getFunctionalImproved(),
                c.getQualityRegressed(),
                c.getQualityImproved(),
                c.getPerformanceRegressed(),
                c.getCostRegressed(),
                c.getReliabilityRegressed(),
                c.getReliabilityImproved(),
                c.getAnyRegressed(),
                dims,
                diag);
    }

    private <T> T parseQuietly(String json, Class<T> clazz, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, clazz);
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asText();
    }
}
