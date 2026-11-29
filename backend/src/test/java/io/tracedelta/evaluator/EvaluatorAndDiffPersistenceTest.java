package io.tracedelta.evaluator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.report.DiffAlignmentStatus;
import io.tracedelta.report.DiffProperties;
import io.tracedelta.report.EvalDiffCaseEntity;
import io.tracedelta.report.EvalDiffCaseMapper;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.report.EvalDiffReportMapper;
import io.tracedelta.report.RegressionDimension;
import io.tracedelta.target.CaseSnapshot;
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
class EvaluatorAndDiffPersistenceTest {

    @Autowired
    private EvalScoreMapper evalScoreMapper;

    @Autowired
    private EvalDiffReportMapper diffReportMapper;

    @Autowired
    private EvalDiffCaseMapper diffCaseMapper;

    @Autowired
    private DiffProperties diffProperties;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void loadsDefaultDiffPropertiesAndDeserializesLegacyCaseSnapshot() throws Exception {
        assertThat(diffProperties.getQualityDropThreshold()).isEqualByComparingTo("0.20");
        assertThat(diffProperties.getLatencyRatioThreshold()).isEqualByComparingTo("1.50");
        assertThat(diffProperties.getLatencyMinDeltaMs()).isEqualTo(100L);
        assertThat(diffProperties.getTokenRatioThreshold()).isEqualByComparingTo("1.30");
        assertThat(diffProperties.getTokenMinDelta()).isEqualTo(20);
        assertThat(diffProperties.getCostRatioThreshold()).isEqualByComparingTo("1.30");
        assertThat(diffProperties.getCostMinDeltaUsd()).isEqualByComparingTo("0.0001");

        String legacyJson = """
                {
                  "caseKey": "c-legacy",
                  "caseHash": "abc123",
                  "inputJson": "{\\"question\\":\\"hi\\"}",
                  "messagesJson": null,
                  "referenceAnswer": "hello"
                }
                """;
        CaseSnapshot snapshot = objectMapper.readValue(legacyJson, CaseSnapshot.class);
        assertThat(snapshot.caseKey()).isEqualTo("c-legacy");
        assertThat(snapshot.referenceAnswer()).isEqualTo("hello");
        assertThat(snapshot.assertionsJson()).isNull();
        assertThat(snapshot.expectedDocIdsJson()).isNull();

        CaseSnapshot full = new CaseSnapshot(
                "c-full",
                "def456",
                "{\"question\":\"q\"}",
                null,
                "ans",
                "[{\"type\":\"json_valid\"}]",
                "[\"doc-1\"]");
        assertThat(full.assertionsJson()).contains("json_valid");
        assertThat(full.expectedDocIdsJson()).contains("doc-1");
        assertThat(RegressionDimension.values()).hasSize(5);
    }

    @Test
    void insertsAggregatesEnforcesUniquenessAndDeletesEvalScores() {
        long run1 = 91001L;
        long run2 = 91002L;
        long res1 = 92001L;
        long res2 = 92002L;
        long res3 = 92003L;

        evalScoreMapper.insert(buildScore(run1, res1, "k1", "json_valid", 0, "1.0000", true));
        evalScoreMapper.insert(buildScore(run1, res1, "k1", "contains", 1, "1.0000", true));
        evalScoreMapper.insert(buildScore(run1, res2, "k2", "json_valid", 0, "0.0000", false));
        evalScoreMapper.insert(buildScore(run2, res3, "k1", "json_valid", 0, "1.0000", true));

        List<EvalScoreEntity> result1Scores = evalScoreMapper.findByResultIdOrdered(res1);
        assertThat(result1Scores).hasSize(2);
        assertThat(result1Scores.get(0).getEvaluatorType()).isEqualTo("json_valid");
        assertThat(result1Scores.get(1).getEvaluatorType()).isEqualTo("contains");

        List<EvaluatorBreakdownRow> breakdown = evalScoreMapper.aggregateByEvaluatorType(run1);
        assertThat(breakdown).hasSize(2);
        EvaluatorBreakdownRow containsRow = breakdown.stream()
                .filter(r -> "contains".equals(r.getEvaluatorType()))
                .findFirst()
                .orElseThrow();
        assertThat(containsRow.getTotalCount()).isEqualTo(1L);
        assertThat(containsRow.getPassedCount()).isEqualTo(1L);
        assertThat(containsRow.getAvgScore()).isEqualByComparingTo("1.0000");

        EvaluatorBreakdownRow jsonRow = breakdown.stream()
                .filter(r -> "json_valid".equals(r.getEvaluatorType()))
                .findFirst()
                .orElseThrow();
        assertThat(jsonRow.getTotalCount()).isEqualTo(2L);
        assertThat(jsonRow.getPassedCount()).isEqualTo(1L);
        assertThat(jsonRow.getAvgScore()).isEqualByComparingTo("0.5000");

        assertThatThrownBy(() -> evalScoreMapper.insert(
                buildScore(run1, res1, "k1", "json_valid", 0, "0.0000", false)))
                .isInstanceOf(DataIntegrityViolationException.class);

        int deletedRun1 = evalScoreMapper.deleteByRunId(run1);
        assertThat(deletedRun1).isEqualTo(3);
        assertThat(evalScoreMapper.findByRunIdOrdered(run1)).isEmpty();
        assertThat(evalScoreMapper.findByRunIdOrdered(run2)).hasSize(1);
        evalScoreMapper.deleteByRunId(run2);
    }

    @Test
    void insertsQueriesAndDeletesDiffReportAndCasesByRunId() {
        long baseRunId = 93001L;
        long candRunId = 93002L;
        long otherBaseRunId = 93003L;
        long otherCandRunId = 93004L;

        EvalDiffReportEntity report1 = buildDiffReport("diff-1", baseRunId, candRunId);
        diffReportMapper.insert(report1);
        EvalDiffReportEntity report2 = buildDiffReport("diff-2", otherBaseRunId, otherCandRunId);
        diffReportMapper.insert(report2);

        EvalDiffCaseEntity case1 = buildDiffCase(report1.getId(), "k1", true);
        diffCaseMapper.insert(case1);
        EvalDiffCaseEntity case2 = buildDiffCase(report2.getId(), "k1", false);
        diffCaseMapper.insert(case2);

        assertThat(diffReportMapper.findIdsByRunId(baseRunId)).containsExactly(report1.getId());
        assertThat(diffReportMapper.findIdsByRunId(candRunId)).containsExactly(report1.getId());

        int deletedCases = diffCaseMapper.deleteByRunId(baseRunId);
        int deletedReports = diffReportMapper.deleteByRunId(baseRunId);
        assertThat(deletedCases).isEqualTo(1);
        assertThat(deletedReports).isEqualTo(1);

        assertThat(diffReportMapper.selectById(report1.getId())).isNull();
        assertThat(diffReportMapper.selectById(report2.getId())).isNotNull();
        assertThat(diffCaseMapper.selectById(case2.getId())).isNotNull();

        diffCaseMapper.deleteByDiffId(report2.getId());
        diffReportMapper.deleteById(report2.getId());
    }

    private EvalScoreEntity buildScore(
            long runId, long resultId, String caseKey, String type, int idx, String score, boolean passed) {
        EvalScoreEntity e = new EvalScoreEntity();
        e.setRunId(runId);
        e.setEvalResultId(resultId);
        e.setCaseKey(caseKey);
        e.setEvaluatorType(type);
        e.setEvaluatorName("rule:" + type);
        e.setAssertionIndex(idx);
        e.setScore(new BigDecimal(score));
        e.setPassed(passed);
        e.setReason(passed ? "ok" : "failed");
        e.setDetailJson("{}");
        e.setCreatedAt(LocalDateTime.now());
        return e;
    }

    private EvalDiffReportEntity buildDiffReport(String name, long baseRunId, long candRunId) {
        EvalDiffReportEntity r = new EvalDiffReportEntity();
        r.setName(name);
        r.setBaseRunId(baseRunId);
        r.setCandidateRunId(candRunId);
        r.setBaseRunNameSnapshot("base-run");
        r.setCandidateRunNameSnapshot("cand-run");
        r.setThresholdsJson("{}");
        r.setAlignedCases(1);
        r.setFairAlignedCases(1);
        r.setUnfairCases(0);
        r.setBaseOnlyCases(0);
        r.setCandidateOnlyCases(0);
        r.setFunctionalRegressions(1);
        r.setFunctionalImprovements(0);
        r.setQualityRegressions(1);
        r.setQualityImprovements(0);
        r.setPerformanceRegressions(0);
        r.setCostRegressions(0);
        r.setReliabilityRegressions(0);
        r.setReliabilityImprovements(0);
        r.setBaseTotalTokens(100L);
        r.setCandidateTotalTokens(110L);
        r.setBaseTotalCostUsd(BigDecimal.ZERO);
        r.setCandidateTotalCostUsd(BigDecimal.ZERO);
        r.setCreatedAt(LocalDateTime.now());
        return r;
    }

    private EvalDiffCaseEntity buildDiffCase(long diffId, String caseKey, boolean regressed) {
        EvalDiffCaseEntity c = new EvalDiffCaseEntity();
        c.setDiffId(diffId);
        c.setCaseKey(caseKey);
        c.setAlignmentStatus(DiffAlignmentStatus.ALIGNED.name());
        c.setFairComparison(true);
        c.setFunctionalRegressed(regressed);
        c.setFunctionalImproved(false);
        c.setQualityRegressed(regressed);
        c.setQualityImproved(false);
        c.setPerformanceRegressed(false);
        c.setCostRegressed(false);
        c.setReliabilityRegressed(false);
        c.setReliabilityImproved(false);
        c.setAnyRegressed(regressed);
        return c;
    }
}
