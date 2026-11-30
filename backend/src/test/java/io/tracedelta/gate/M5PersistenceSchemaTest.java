package io.tracedelta.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvaluationConfigSnapshot;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.rag.RagChunkEntity;
import io.tracedelta.rag.RagChunkMapper;
import io.tracedelta.rag.RagCorpusEntity;
import io.tracedelta.rag.RagCorpusMapper;
import io.tracedelta.rag.RetrievalMode;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.report.EvalDiffReportMapper;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalRunMapper;
import io.tracedelta.runner.EvalRunStatus;
import io.tracedelta.runner.EvalRunType;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.target.TargetType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class M5PersistenceSchemaTest {

    @Autowired
    private GateRuleMapper gateRuleMapper;

    @Autowired
    private GateResultMapper gateResultMapper;

    @Autowired
    private RagCorpusMapper ragCorpusMapper;

    @Autowired
    private RagChunkMapper ragChunkMapper;

    @Autowired
    private EvalRunMapper evalRunMapper;

    @Autowired
    private EvalDiffReportMapper diffReportMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deserializesLegacyM4SnapshotsAndSupportsNewRagAndJudgeFields() throws Exception {
        String legacyEvalConfig = """
                {"ruleEvalEnabled":true}
                """;
        EvaluationConfigSnapshot legacyEval = objectMapper.readValue(legacyEvalConfig, EvaluationConfigSnapshot.class);
        assertThat(legacyEval.ruleEvalEnabled()).isTrue();
        assertThat(legacyEval.llmJudgeEnabled()).isFalse();
        assertThat(legacyEval.effectivePassMinRawScore()).isEqualTo(4);

        EvaluationConfigSnapshot judgeEval = EvaluationConfigSnapshot.withJudge(
                true,
                10L,
                "mock-judge",
                ProviderType.MOCK,
                null,
                "mock-good",
                null,
                "{\"profile\":\"mock-good\"}",
                null,
                4);
        assertThat(judgeEval.llmJudgeEnabled()).isTrue();
        assertThat(judgeEval.judgePassThresholdScore()).isEqualByComparingTo("0.7500");

        String legacyTargetJson = """
                {
                  "targetType": "PROMPT",
                  "providerId": 1,
                  "providerName": "mock",
                  "providerType": "MOCK",
                  "model": "mock-good",
                  "userPromptTemplate": "{{question}}"
                }
                """;
        TargetConfigSnapshot legacyTarget = objectMapper.readValue(legacyTargetJson, TargetConfigSnapshot.class);
        assertThat(legacyTarget.targetType()).isEqualTo(TargetType.PROMPT);
        assertThat(legacyTarget.ragCorpusId()).isNull();

        TargetConfigSnapshot ragTarget = TargetConfigSnapshot.forRag(
                1L,
                "mock-rag-llm",
                ProviderType.MOCK,
                null,
                "mock-good",
                null,
                null,
                "sys",
                "Context:\n{{context}}\nQ: {{question}}",
                77L,
                "zh-tech-corpus",
                RetrievalMode.HYBRID.name(),
                3,
                0.5,
                null,
                null);
        assertThat(ragTarget.targetType()).isEqualTo(TargetType.RAG);
        assertThat(ragTarget.ragCorpusId()).isEqualTo(77L);
        assertThat(ragTarget.ragRetrievalMode()).isEqualTo("HYBRID");
        assertThat(ragTarget.ragTopK()).isEqualTo(3);
    }

    @Test
    void persistsGateRulesResultsAndCascadeDeletesByRunAndDiff() {
        LocalDateTime now = LocalDateTime.now();

        GateRuleEntity rule = new GateRuleEntity();
        rule.setName("m5-schema-run-gate-" + System.nanoTime());
        rule.setDescription("Run gate test");
        rule.setScope(GateScope.RUN.name());
        rule.setEnabled(true);
        rule.setConditionsJson("[{\"metric\":\"PASS_RATE\",\"operator\":\"GTE\",\"threshold\":0.8}]");
        rule.setCreatedAt(now);
        rule.setUpdatedAt(now);
        gateRuleMapper.insert(rule);
        assertThat(rule.getId()).isNotNull();

        GateRuleEntity duplicate = new GateRuleEntity();
        duplicate.setName(rule.getName());
        duplicate.setScope(GateScope.RUN.name());
        duplicate.setEnabled(true);
        duplicate.setConditionsJson("[]");
        duplicate.setCreatedAt(now);
        duplicate.setUpdatedAt(now);
        assertThatThrownBy(() -> gateRuleMapper.insert(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);

        long runId = 98001L;
        EvalDiffReportEntity diff = new EvalDiffReportEntity();
        diff.setName("diff-for-gate");
        diff.setBaseRunId(runId);
        diff.setCandidateRunId(98002L);
        diff.setBaseRunNameSnapshot("base");
        diff.setCandidateRunNameSnapshot("cand");
        diff.setThresholdsJson("{}");
        diff.setAlignedCases(1);
        diff.setFairAlignedCases(1);
        diff.setUnfairCases(0);
        diff.setBaseOnlyCases(0);
        diff.setCandidateOnlyCases(0);
        diff.setFunctionalRegressions(0);
        diff.setFunctionalImprovements(0);
        diff.setQualityRegressions(0);
        diff.setQualityImprovements(0);
        diff.setPerformanceRegressions(0);
        diff.setCostRegressions(0);
        diff.setReliabilityRegressions(0);
        diff.setReliabilityImprovements(0);
        diff.setBaseTotalTokens(0L);
        diff.setCandidateTotalTokens(0L);
        diff.setBaseTotalCostUsd(BigDecimal.ZERO);
        diff.setCandidateTotalCostUsd(BigDecimal.ZERO);
        diff.setCreatedAt(now);
        diffReportMapper.insert(diff);

        GateResultEntity runGateRes = buildGateResult(rule.getId(), rule.getName(), GateScope.RUN, runId, GateStatus.PASSED, now);
        gateResultMapper.insert(runGateRes);
        GateResultEntity diffGateRes = buildGateResult(rule.getId(), rule.getName(), GateScope.DIFF, diff.getId(), GateStatus.BLOCKED, now);
        gateResultMapper.insert(diffGateRes);

        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.RUN.name(), runId)).hasSize(1);
        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.DIFF.name(), diff.getId())).hasSize(1);

        int deletedDiffGate = gateResultMapper.deleteDiffResultsByRunId(runId);
        assertThat(deletedDiffGate).isEqualTo(1);
        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.DIFF.name(), diff.getId())).isEmpty();

        int deletedRunGate = gateResultMapper.deleteByScopeAndTarget(GateScope.RUN.name(), runId);
        assertThat(deletedRunGate).isEqualTo(1);

        diffReportMapper.deleteById(diff.getId());
        gateRuleMapper.deleteById(rule.getId());
    }

    @Test
    void persistsRagCorpusChunksAndEvalRunM5Columns() {
        LocalDateTime now = LocalDateTime.now();

        RagCorpusEntity corpus = new RagCorpusEntity();
        corpus.setName("m5-schema-corpus-" + System.nanoTime());
        corpus.setDescription("test corpus");
        corpus.setBuiltin(false);
        corpus.setChunkSize(260);
        corpus.setChunkOverlap(40);
        corpus.setDocumentCount(1);
        corpus.setChunkCount(2);
        corpus.setIndexedAt(now);
        corpus.setCreatedAt(now);
        corpus.setUpdatedAt(now);
        ragCorpusMapper.insert(corpus);

        RagChunkEntity c1 = buildChunk(corpus.getId(), "doc-01", "doc-01#c0", "标题1", "虚拟线程调度内容", now);
        RagChunkEntity c2 = buildChunk(corpus.getId(), "doc-01", "doc-01#c1", "标题1", "令牌桶限流内容", now);
        ragChunkMapper.insert(c1);
        ragChunkMapper.insert(c2);

        assertThat(ragChunkMapper.findByCorpusIdOrdered(corpus.getId())).hasSize(2);
        assertThatThrownBy(() -> ragChunkMapper.insert(
                buildChunk(corpus.getId(), "doc-01", "doc-01#c0", "dup", "dup", now)))
                .isInstanceOf(DataIntegrityViolationException.class);

        EvalRunEntity run = new EvalRunEntity();
        run.setName("m5-rescore-run");
        run.setRunType(EvalRunType.RESCORE.name());
        run.setSourceRunId(12345L);
        run.setRagCorpusId(corpus.getId());
        run.setLlmJudgeEnabled(true);
        run.setGateRuleId(777L);
        run.setStatus(EvalRunStatus.COMPLETED.name());
        run.setDatasetId(1L);
        run.setDatasetVersionId(1L);
        run.setDatasetNameSnapshot("ds");
        run.setDatasetVersionNo(1);
        run.setTargetType(TargetType.RAG.name());
        run.setProviderNameSnapshot("mock");
        run.setModelSnapshot("mock-good");
        run.setTargetConfigSnapshotJson("{}");
        run.setConcurrency(4);
        run.setMaxAttempts(3);
        run.setRequestTimeoutMs(10000L);
        run.setRateLimitPerSec(10.0);
        run.setRateLimitBurst(10);
        run.setRetryBaseDelayMs(100L);
        run.setRetryMaxDelayMs(1000L);
        run.setTotalCases(1);
        run.setCompletedCases(1);
        run.setSucceededCases(1);
        run.setFailedCases(0);
        run.setSkippedCases(0);
        run.setTotalInputTokens(0L);
        run.setTotalOutputTokens(0L);
        run.setTotalCostUsd(BigDecimal.ZERO);
        run.setBudgetExceeded(false);
        run.setInterruptedAttemptCount(0);
        run.setRateLimitDegraded(false);
        run.setCancelRequested(false);
        run.setTraceIncomplete(false);
        run.setTraceDroppedCount(0);
        run.setRuleEvalEnabled(true);
        run.setScoredCases(1);
        run.setPassedCases(1);
        run.setScoreFailedCases(0);
        run.setUnscoredCases(0);
        run.setCreatedAt(now);
        run.setUpdatedAt(now);
        evalRunMapper.insert(run);

        EvalRunEntity reloaded = evalRunMapper.selectById(run.getId());
        assertThat(reloaded.getSourceRunId()).isEqualTo(12345L);
        assertThat(reloaded.getRagCorpusId()).isEqualTo(corpus.getId());
        assertThat(reloaded.getLlmJudgeEnabled()).isTrue();
        assertThat(reloaded.getGateRuleId()).isEqualTo(777L);

        evalRunMapper.deleteById(run.getId());
        assertThat(ragChunkMapper.deleteByCorpusId(corpus.getId())).isEqualTo(2);
        ragCorpusMapper.deleteById(corpus.getId());
    }

    private GateResultEntity buildGateResult(
            Long ruleId, String ruleName, GateScope scope, Long targetId, GateStatus status, LocalDateTime now) {
        GateResultEntity res = new GateResultEntity();
        res.setGateRuleId(ruleId);
        res.setGateRuleNameSnapshot(ruleName);
        res.setScope(scope.name());
        res.setTargetId(targetId);
        res.setTargetNameSnapshot("target-" + targetId);
        res.setStatus(status.name());
        res.setTotalChecks(1);
        res.setPassedChecks(status == GateStatus.PASSED ? 1 : 0);
        res.setFailedChecks(status == GateStatus.PASSED ? 0 : 1);
        res.setRuleSnapshotJson("[]");
        res.setTriggersJson("[]");
        res.setEvaluatedAt(now);
        return res;
    }

    private RagChunkEntity buildChunk(
            Long corpusId, String docId, String chunkKey, String title, String content, LocalDateTime now) {
        RagChunkEntity c = new RagChunkEntity();
        c.setCorpusId(corpusId);
        c.setDocId(docId);
        c.setChunkKey(chunkKey);
        c.setTitle(title);
        c.setContent(content);
        c.setCharCount(content.length());
        c.setEmbeddingJson("[0.5,0.5]");
        c.setEmbeddingDim(2);
        c.setCreatedAt(now);
        return c;
    }
}
