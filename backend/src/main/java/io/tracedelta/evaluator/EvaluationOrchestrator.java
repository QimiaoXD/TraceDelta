package io.tracedelta.evaluator;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.dataset.CaseAssertion;
import io.tracedelta.evaluator.judge.LlmJudgeEvaluator;
import io.tracedelta.evaluator.judge.LlmJudgeOutcome;
import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalScoreConclusion;
import io.tracedelta.runner.RunControlHandle;
import io.tracedelta.target.CaseSnapshot;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EvaluationOrchestrator {

    public static final String LLM_JUDGE_EVALUATOR_TYPE = "llm_judge";

    private static final Logger log = LoggerFactory.getLogger(EvaluationOrchestrator.class);
    private static final int MAX_REASON_LEN = 980;
    private static final int MAX_PERSIST_ATTEMPTS = 3;
    private static final TypeReference<List<CaseAssertion>> ASSERTION_LIST_TYPE = new TypeReference<>() {};

    private final RuleEvaluatorRegistry registry;
    private final EvalScoreMapper scoreMapper;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final LlmJudgeEvaluator llmJudgeEvaluator;

    public EvaluationOrchestrator(
            RuleEvaluatorRegistry registry,
            EvalScoreMapper scoreMapper,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper) {
        this(registry, scoreMapper, transactionTemplate, objectMapper, null);
    }

    @Autowired
    public EvaluationOrchestrator(
            RuleEvaluatorRegistry registry,
            EvalScoreMapper scoreMapper,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            LlmJudgeEvaluator llmJudgeEvaluator) {
        this.registry = registry;
        this.scoreMapper = scoreMapper;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.llmJudgeEvaluator = llmJudgeEvaluator;
    }

    public CaseScoreSummary evaluateAndPersist(
            EvalRunEntity run,
            EvalResultEntity result,
            CaseSnapshot snapshot,
            String outputText) {
        return evaluateAndPersist(run, result, snapshot, outputText, null);
    }

    public CaseScoreSummary evaluateAndPersist(
            EvalRunEntity run,
            EvalResultEntity result,
            CaseSnapshot snapshot,
            String outputText,
            RunControlHandle handle) {
        EvaluationConfigSnapshot evalConfig = resolveEvalConfig(run);
        boolean ruleEnabled = evalConfig.ruleEvalEnabled();
        boolean judgeEnabled = evalConfig.llmJudgeEnabled() && llmJudgeEvaluator != null;

        if (!ruleEnabled && !judgeEnabled) {
            return CaseScoreSummary.unscored();
        }

        LocalDateTime now = LocalDateTime.now();
        List<EvalScoreEntity> scoreRows = new ArrayList<>();
        BigDecimal scoreSum = BigDecimal.ZERO;
        int passedCount = 0;
        String firstFailedType = null;
        String firstFailedReason = null;

        if (ruleEnabled && snapshot != null && snapshot.assertionsJson() != null && !snapshot.assertionsJson().isBlank()) {
            List<CaseAssertion> assertions = parseAssertions(run, result, snapshot);
            for (int i = 0; i < assertions.size(); i++) {
                CaseAssertion assertion = assertions.get(i);
                String canonicalType = assertion.type().trim().toLowerCase(Locale.ROOT);
                RuleEvalOutcome outcome = evaluateSingle(canonicalType, snapshot, outputText, assertion, i);

                BigDecimal normalizedScore = clampScore(outcome.score());
                scoreSum = scoreSum.add(normalizedScore);
                if (outcome.passed()) {
                    passedCount++;
                } else if (firstFailedType == null) {
                    firstFailedType = canonicalType;
                    firstFailedReason = truncate(outcome.reason());
                }

                EvalScoreEntity row = new EvalScoreEntity();
                row.setRunId(run.getId());
                row.setEvalResultId(result.getId());
                row.setCaseKey(result.getCaseKey());
                row.setEvaluatorType(canonicalType);
                row.setEvaluatorName("rule:" + canonicalType);
                row.setAssertionIndex(i);
                row.setScore(normalizedScore);
                row.setPassed(outcome.passed());
                row.setReason(truncate(outcome.reason()));
                row.setDetailJson(writeJsonQuietly(outcome.detail()));
                row.setCreatedAt(now);
                scoreRows.add(row);
            }
        }

        String judgeModel = null;
        Integer judgeRawScore = null;
        int judgeInTokens = 0;
        int judgeOutTokens = 0;
        BigDecimal judgeCost = BigDecimal.ZERO;
        String judgeErrorType = null;
        CostAccountingStatus judgeCostStatus = CostAccountingStatus.KNOWN_ZERO;
        String judgeProviderType = null;
        boolean judgeInvoked = false;

        if (judgeEnabled) {
            judgeInvoked = true;
            judgeProviderType = evalConfig.judgeProviderType() == null ? null : evalConfig.judgeProviderType().name();
            LlmJudgeOutcome judge = llmJudgeEvaluator.evaluate(run, evalConfig, snapshot, outputText, handle);
            judgeModel = judge.judgeModel();
            judgeRawScore = judge.rawScore();
            judgeInTokens = judge.inputTokens();
            judgeOutTokens = judge.outputTokens();
            judgeCostStatus = judge.costStatus() == null ? CostAccountingStatus.KNOWN_ZERO : judge.costStatus();
            judgeCost = judgeCostStatus == CostAccountingStatus.UNKNOWN
                    ? null
                    : (judge.estimatedCostUsd() == null ? BigDecimal.ZERO : judge.estimatedCostUsd());
            judgeErrorType = judge.errorType();

            BigDecimal normalizedScore = clampScore(judge.normalizedScore());
            scoreSum = scoreSum.add(normalizedScore);
            if (judge.passed()) {
                passedCount++;
            } else if (firstFailedType == null) {
                firstFailedType = LLM_JUDGE_EVALUATOR_TYPE;
                firstFailedReason = truncate(judge.reason());
            }

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("rawScore", judge.rawScore());
            detail.put("minRawScore", evalConfig.effectivePassMinRawScore());
            detail.put("judgeModel", judge.judgeModel());
            detail.put("latencyMs", judge.latencyMs());
            detail.put("inputTokens", judge.inputTokens());
            detail.put("outputTokens", judge.outputTokens());
            detail.put("estimatedCostUsd", judgeCost);
            detail.put("costStatus", judgeCostStatus.name());
            if (judge.errorType() != null) {
                detail.put("errorType", judge.errorType());
            }

            EvalScoreEntity judgeRow = new EvalScoreEntity();
            judgeRow.setRunId(run.getId());
            judgeRow.setEvalResultId(result.getId());
            judgeRow.setCaseKey(result.getCaseKey());
            judgeRow.setEvaluatorType(LLM_JUDGE_EVALUATOR_TYPE);
            judgeRow.setEvaluatorName("llm_judge:" + (judge.judgeModel() == null ? "default" : judge.judgeModel()));
            judgeRow.setAssertionIndex(0);
            judgeRow.setScore(normalizedScore);
            judgeRow.setPassed(judge.passed());
            judgeRow.setReason(truncate(judge.reason()));
            judgeRow.setDetailJson(writeJsonQuietly(detail));
            judgeRow.setCreatedAt(now);
            scoreRows.add(judgeRow);
        }

        if (scoreRows.isEmpty()) {
            return CaseScoreSummary.unscored();
        }

        boolean allPassed = passedCount == scoreRows.size();
        BigDecimal qualityScore = scoreSum.divide(
                BigDecimal.valueOf(scoreRows.size()), 4, RoundingMode.HALF_UP);
        EvalScoreConclusion conclusion = allPassed ? EvalScoreConclusion.PASSED : EvalScoreConclusion.FAILED;

        persistScoresSafely(result.getId(), scoreRows);

        return new CaseScoreSummary(
                conclusion,
                qualityScore,
                scoreRows.size(),
                passedCount,
                firstFailedType,
                firstFailedReason,
                scoreRows,
                judgeModel,
                judgeRawScore,
                judgeInTokens,
                judgeOutTokens,
                judgeCost,
                judgeErrorType,
                judgeCostStatus,
                judgeProviderType,
                judgeInvoked);
    }

    private EvaluationConfigSnapshot resolveEvalConfig(EvalRunEntity run) {
        if (run.getEvaluatorConfigSnapshotJson() != null && !run.getEvaluatorConfigSnapshotJson().isBlank()) {
            try {
                return objectMapper.readValue(run.getEvaluatorConfigSnapshotJson(), EvaluationConfigSnapshot.class);
            } catch (Exception ex) {
                log.warn("Failed to parse evaluatorConfigSnapshotJson for run={}: {}", run.getId(), ex.getMessage());
            }
        }
        return new EvaluationConfigSnapshot(Boolean.TRUE.equals(run.getRuleEvalEnabled()));
    }

    private List<CaseAssertion> parseAssertions(EvalRunEntity run, EvalResultEntity result, CaseSnapshot snapshot) {
        try {
            List<CaseAssertion> assertions = objectMapper.readValue(snapshot.assertionsJson(), ASSERTION_LIST_TYPE);
            return assertions == null ? List.of() : assertions;
        } catch (Exception ex) {
            log.warn("Failed to parse frozen assertions for run={} case={}: {}",
                    run.getId(), result.getCaseKey(), ex.getMessage());
            return List.of();
        }
    }

    /**
     * Avoids MySQL InnoDB gap-lock deadlocks under high virtual-thread concurrency:
     * never issue a secondary-index range DELETE on non-existent rows; instead perform a
     * non-locking read first and delete stale rows strictly by primary key, with bounded
     * retry on transient ConcurrencyFailureException.
     */
    private void persistScoresSafely(Long resultId, List<EvalScoreEntity> scoreRows) {
        for (int attempt = 1; attempt <= MAX_PERSIST_ATTEMPTS; attempt++) {
            try {
                List<EvalScoreEntity> existing = scoreMapper.findByResultIdOrdered(resultId);
                transactionTemplate.executeWithoutResult(status -> {
                    if (existing != null && !existing.isEmpty()) {
                        for (EvalScoreEntity stale : existing) {
                            if (stale.getId() != null) {
                                scoreMapper.deleteById(stale.getId());
                            }
                        }
                    }
                    for (EvalScoreEntity row : scoreRows) {
                        row.setId(null);
                        scoreMapper.insert(row);
                    }
                });
                return;
            } catch (ConcurrencyFailureException ex) {
                if (attempt == MAX_PERSIST_ATTEMPTS) {
                    throw ex;
                }
                log.warn("Transient DB concurrency conflict while persisting eval_score for resultId={} (attempt {}/{}), retrying",
                        resultId, attempt, MAX_PERSIST_ATTEMPTS);
                try {
                    Thread.sleep(10L * attempt + ThreadLocalRandom.current().nextLong(5L, 25L));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
    }

    private RuleEvalOutcome evaluateSingle(
            String canonicalType,
            CaseSnapshot snapshot,
            String outputText,
            CaseAssertion assertion,
            int index) {
        Optional<RuleAssertionEvaluator> evaluator = registry.find(canonicalType);
        if (evaluator.isEmpty()) {
            return RuleEvalOutcome.fail(
                    "Unsupported evaluator type: " + canonicalType,
                    Map.of("type", canonicalType));
        }
        try {
            return evaluator.get().evaluate(new RuleEvalContext(snapshot, outputText, assertion, index));
        } catch (Exception ex) {
            log.warn("Unexpected rule evaluator failure type={} idx={}: {}", canonicalType, index, ex.getMessage());
            return RuleEvalOutcome.fail(
                    "Evaluator runtime error: " + ex.getMessage(),
                    Map.of("type", canonicalType));
        }
    }

    private static BigDecimal clampScore(BigDecimal raw) {
        if (raw == null) {
            return RuleEvalOutcome.SCORE_FAIL;
        }
        if (raw.compareTo(BigDecimal.ZERO) < 0) {
            return RuleEvalOutcome.SCORE_FAIL;
        }
        if (raw.compareTo(BigDecimal.ONE) > 0) {
            return RuleEvalOutcome.SCORE_PASS;
        }
        return raw.setScale(4, RoundingMode.HALF_UP);
    }

    private String writeJsonQuietly(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String truncate(String msg) {
        if (msg == null || msg.length() <= MAX_REASON_LEN) {
            return msg;
        }
        return msg.substring(0, MAX_REASON_LEN) + "...";
    }
}
