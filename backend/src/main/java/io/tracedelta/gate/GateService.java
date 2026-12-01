package io.tracedelta.gate;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.report.DiffComparabilitySummary;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.report.EvalDiffReportMapper;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalRunMapper;
import io.tracedelta.runner.EvalRunStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class GateService {

    private static final TypeReference<List<GateCondition>> CONDITION_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<GateCheckTrigger>> TRIGGER_LIST_TYPE = new TypeReference<>() {};

    private final GateRuleMapper ruleMapper;
    private final GateResultMapper resultMapper;
    private final EvalRunMapper runMapper;
    private final EvalDiffReportMapper diffReportMapper;
    private final QualityGateEngine engine;
    private final ObjectMapper objectMapper;

    public GateService(
            GateRuleMapper ruleMapper,
            GateResultMapper resultMapper,
            EvalRunMapper runMapper,
            EvalDiffReportMapper diffReportMapper,
            QualityGateEngine engine,
            ObjectMapper objectMapper) {
        this.ruleMapper = ruleMapper;
        this.resultMapper = resultMapper;
        this.runMapper = runMapper;
        this.diffReportMapper = diffReportMapper;
        this.engine = engine;
        this.objectMapper = objectMapper;
    }

    public GateRuleView createRule(GateRuleUpsertRequest request) {
        validateRuleRequest(request);
        LocalDateTime now = LocalDateTime.now();
        GateRuleEntity entity = new GateRuleEntity();
        entity.setName(request.name().trim());
        entity.setDescription(trimOrNull(request.description()));
        entity.setScope(request.scope().name());
        entity.setEnabled(request.enabled() == null || request.enabled());
        entity.setConditionsJson(writeJson(request.conditions()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        try {
            ruleMapper.insert(entity);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.INVALID_STATE, "门禁规则名称已存在: " + entity.getName());
        }
        return toRuleView(entity);
    }

    public List<GateRuleView> listRules(GateScope scopeFilter) {
        LambdaQueryWrapper<GateRuleEntity> query = new LambdaQueryWrapper<GateRuleEntity>()
                .orderByDesc(GateRuleEntity::getId);
        if (scopeFilter != null) {
            query.eq(GateRuleEntity::getScope, scopeFilter.name());
        }
        return ruleMapper.selectList(query).stream()
                .map(this::toRuleView)
                .toList();
    }

    public GateRuleView getRule(Long id) {
        return toRuleView(getRuleOrThrow(id));
    }

    public GateRuleView updateRule(Long id, GateRuleUpsertRequest request) {
        validateRuleRequest(request);
        GateRuleEntity existing = getRuleOrThrow(id);
        existing.setName(request.name().trim());
        existing.setDescription(trimOrNull(request.description()));
        existing.setScope(request.scope().name());
        existing.setEnabled(request.enabled() == null ? existing.getEnabled() : request.enabled());
        existing.setConditionsJson(writeJson(request.conditions()));
        existing.setUpdatedAt(LocalDateTime.now());
        try {
            ruleMapper.updateById(existing);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.INVALID_STATE, "门禁规则名称已存在: " + existing.getName());
        }
        return toRuleView(existing);
    }

    public void deleteRule(Long id) {
        getRuleOrThrow(id);
        ruleMapper.deleteById(id);
    }

    public GateResultView evaluateGate(EvaluateGateRequest request) {
        if (request == null || request.ruleId() == null || request.scope() == null || request.targetId() == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "必须指定 ruleId、scope 与 targetId");
        }
        GateRuleEntity rule = getRuleOrThrow(request.ruleId());
        GateScope ruleScope = GateScope.valueOf(rule.getScope());
        if (ruleScope != request.scope()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    "门禁规则作用域（" + ruleScope + "）与目标类型（" + request.scope() + "）不匹配");
        }
        List<GateCondition> conditions = parseConditions(rule.getConditionsJson());
        if (conditions.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "门禁规则不包含有效条件");
        }

        String targetName;
        QualityGateEngine.GateEvaluationOutcome outcome;
        if (ruleScope == GateScope.RUN) {
            EvalRunEntity run = runMapper.selectById(request.targetId());
            if (run == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "评测任务不存在: " + request.targetId());
            }
            EvalRunStatus status = EvalRunStatus.valueOf(run.getStatus());
            if (!status.isTerminal()) {
                throw new BizException(
                        ErrorCode.INVALID_STATE,
                        "评测任务尚未进入终态，无法执行质量门禁判定: " + status.name());
            }
            targetName = run.getName();
            outcome = engine.evaluateRun(conditions, run);
        } else {
            EvalDiffReportEntity diff = diffReportMapper.selectById(request.targetId());
            if (diff == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "回归对比报告不存在: " + request.targetId());
            }
            EvalRunEntity baseRun = diff.getBaseRunId() == null ? null : runMapper.selectById(diff.getBaseRunId());
            EvalRunEntity candRun = diff.getCandidateRunId() == null ? null : runMapper.selectById(diff.getCandidateRunId());
            DiffComparabilitySummary comparability =
                    DiffComparabilitySummary.resolve(diff, baseRun, candRun, objectMapper);
            targetName = diff.getName();
            outcome = engine.evaluateDiff(conditions, diff, comparability);
        }

        GateResultEntity entity = new GateResultEntity();
        entity.setGateRuleId(rule.getId());
        entity.setGateRuleNameSnapshot(rule.getName());
        entity.setScope(ruleScope.name());
        entity.setTargetId(request.targetId());
        entity.setTargetNameSnapshot(targetName);
        entity.setStatus(outcome.status().name());
        entity.setTotalChecks(outcome.totalChecks());
        entity.setPassedChecks(outcome.passedChecks());
        entity.setFailedChecks(outcome.failedChecks());
        entity.setRuleSnapshotJson(writeJson(conditions));
        entity.setTriggersJson(writeJson(outcome.triggers()));
        entity.setEvaluatedAt(LocalDateTime.now());
        resultMapper.insert(entity);

        return toResultView(entity);
    }

    public List<GateResultView> listResults(GateScope scope, Long targetId) {
        LambdaQueryWrapper<GateResultEntity> query = new LambdaQueryWrapper<GateResultEntity>()
                .orderByDesc(GateResultEntity::getEvaluatedAt)
                .orderByDesc(GateResultEntity::getId);
        if (scope != null) {
            query.eq(GateResultEntity::getScope, scope.name());
        }
        if (targetId != null) {
            query.eq(GateResultEntity::getTargetId, targetId);
        }
        return resultMapper.selectList(query).stream()
                .map(this::toResultView)
                .toList();
    }

    public GateResultView getResult(Long id) {
        GateResultEntity entity = resultMapper.selectById(id);
        if (entity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "门禁判定记录不存在: " + id);
        }
        return toResultView(entity);
    }

    public void validateRuleExistsForScope(Long ruleId, GateScope expectedScope) {
        if (ruleId == null) {
            return;
        }
        GateRuleEntity rule = getRuleOrThrow(ruleId);
        if (!expectedScope.name().equals(rule.getScope())) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    "所选门禁规则作用域为 " + rule.getScope() + "，需要 " + expectedScope.name());
        }
    }

    private void validateRuleRequest(GateRuleUpsertRequest request) {
        if (request == null || request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "门禁规则名称不能为空");
        }
        if (request.scope() == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "必须指定门禁作用域（RUN 或 DIFF）");
        }
        if (request.conditions() == null || request.conditions().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "门禁条件列表不能为空");
        }
        for (int i = 0; i < request.conditions().size(); i++) {
            GateCondition c = request.conditions().get(i);
            if (c == null || c.metric() == null || c.operator() == null || c.threshold() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "第 " + (i + 1) + " 条门禁条件缺少指标、比较符或阈值");
            }
            if (c.metric().scope() != request.scope()) {
                throw new BizException(
                        ErrorCode.VALIDATION_ERROR,
                        "指标 " + c.metric().name() + " 仅适用于 " + c.metric().scope() + " 作用域，不能用于 " + request.scope());
            }
            validateThresholdRange(c.metric(), c.threshold());
        }
    }

    private void validateThresholdRange(GateMetric metric, BigDecimal threshold) {
        switch (metric) {
            case PASS_RATE, AVG_QUALITY_SCORE, EXEC_FAILURE_RATE,
                    PAIRED_COVERAGE_RATIO, SCORING_CONFIG_COMPATIBLE -> {
                if (threshold.compareTo(BigDecimal.ZERO) < 0 || threshold.compareTo(BigDecimal.ONE) > 0) {
                    throw new BizException(ErrorCode.VALIDATION_ERROR, metric.displayName() + " 阈值必须在 [0, 1] 范围内");
                }
            }
            case P95_LATENCY_MS, TOTAL_COST_USD,
                    FUNCTIONAL_REGRESSIONS, QUALITY_REGRESSIONS, PERFORMANCE_REGRESSIONS,
                    COST_REGRESSIONS, RELIABILITY_REGRESSIONS, UNFAIR_CASES,
                    ALIGNED_CASES, FAIR_ALIGNED_CASES -> {
                if (threshold.compareTo(BigDecimal.ZERO) < 0) {
                    throw new BizException(ErrorCode.VALIDATION_ERROR, metric.displayName() + " 阈值不能为负数");
                }
            }
            case PASS_RATE_DELTA, AVG_QUALITY_DELTA -> {
                if (threshold.compareTo(BigDecimal.valueOf(-1)) < 0 || threshold.compareTo(BigDecimal.ONE) > 0) {
                    throw new BizException(ErrorCode.VALIDATION_ERROR, metric.displayName() + " 阈值必须在 [-1, 1] 范围内");
                }
            }
        }
    }

    private GateRuleEntity getRuleOrThrow(Long id) {
        GateRuleEntity rule = ruleMapper.selectById(id);
        if (rule == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "门禁规则不存在: " + id);
        }
        return rule;
    }

    private GateRuleView toRuleView(GateRuleEntity e) {
        return new GateRuleView(
                e.getId(),
                e.getName(),
                e.getDescription(),
                e.getScope(),
                Boolean.TRUE.equals(e.getEnabled()),
                parseConditions(e.getConditionsJson()),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }

    private GateResultView toResultView(GateResultEntity e) {
        return new GateResultView(
                e.getId(),
                e.getGateRuleId(),
                e.getGateRuleNameSnapshot(),
                e.getScope(),
                e.getTargetId(),
                e.getTargetNameSnapshot(),
                e.getStatus(),
                e.getTotalChecks() == null ? 0 : e.getTotalChecks(),
                e.getPassedChecks() == null ? 0 : e.getPassedChecks(),
                e.getFailedChecks() == null ? 0 : e.getFailedChecks(),
                parseConditions(e.getRuleSnapshotJson()),
                parseTriggers(e.getTriggersJson()),
                e.getEvaluatedAt());
    }

    private List<GateCondition> parseConditions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, CONDITION_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<GateCheckTrigger> parseTriggers(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, TRIGGER_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("门禁配置序列化失败: " + ex.getMessage(), ex);
        }
    }

    private static String trimOrNull(String val) {
        if (val == null || val.isBlank()) {
            return null;
        }
        return val.trim();
    }
}
