package io.tracedelta.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.report.EvalDiffReportEntity;
import io.tracedelta.report.EvalDiffReportMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DiffStrictGateComparabilityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalDiffReportMapper diffReportMapper;

    @Test
    void blocksZeroIntersectionDiffEvenWhenRegressionsAndUnfairAreZero() throws Exception {
        String token = loginAsAdmin();
        long providerId = createMockProvider(token, "strict-zero-good-" + System.nanoTime(), "mock-good", 1);

        long dsBase = createDataset(token, "strict-zero-base-" + System.nanoTime());
        List<Map<String, Object>> baseCases = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            baseCases.add(caseWithContains("base-" + i, "Question " + i, "Answer " + i, "Answer " + i));
        }
        importVersion(token, dsBase, baseCases);

        long dsCand = createDataset(token, "strict-zero-cand-" + System.nanoTime());
        importVersion(token, dsCand, List.of(
                caseWithContains("cand-only-1", "Unrelated Q", "Unrelated A", "Unrelated A")));

        long baseRunId = startAndAwaitRun(token, "zero-base", dsBase, 1, providerId, true, false, null);
        long candRunId = startAndAwaitRun(token, "zero-cand", dsCand, 1, providerId, true, false, null);

        JsonNode diff = createDiff(token, "zero-intersection-diff", baseRunId, candRunId);
        assertThat(diff.path("alignedCases").asInt()).isEqualTo(0);
        assertThat(diff.path("fairAlignedCases").asInt()).isEqualTo(0);
        assertThat(diff.path("unfairCases").asInt()).isEqualTo(0);
        assertThat(diff.path("pairedCoverageRatio").asDouble()).isEqualTo(0.0);
        assertThat(diff.path("fairPassRateDelta").isNull()).isTrue();

        long ruleId = createDiffGateRule(token, "strict-zero-rule-" + System.nanoTime(), List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0),
                Map.of("metric", "UNFAIR_CASES", "operator", "LTE", "threshold", 0)));

        JsonNode gate = evaluateDiffGate(token, ruleId, diff.path("id").asLong());
        assertThat(gate.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(gate.path("failedChecks").asInt()).isGreaterThan(0);
        assertThat(triggerMessages(gate)).anySatisfy(msg -> assertThat(msg).contains("共同用例"));
    }

    @Test
    void blocksDeletingFailingCasesAndComputesFairPassRateDeltaOnComparableIntersection() throws Exception {
        String token = loginAsAdmin();
        long sloppyProviderId = createMockProvider(token, "strict-del-sloppy-" + System.nanoTime(), "mock-sloppy", 7);
        long goodProviderId = createMockProvider(token, "strict-del-good-" + System.nanoTime(), "mock-good", 7);

        long dsId = createDataset(token, "strict-del-ds-" + System.nanoTime());
        List<Map<String, Object>> v1Cases = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            v1Cases.add(caseWithContains("k-" + i, "Question " + i, "Expected-" + i, "Expected-" + i));
        }
        importVersion(token, dsId, v1Cases);

        // Run v1 on mock-sloppy so some cases fail
        long baseRunId = startAndAwaitRun(token, "del-base", dsId, 1, sloppyProviderId, true, false, null);
        JsonNode baseResults = getJson(token, "/api/runs/" + baseRunId + "/results");
        List<Map<String, Object>> v2OnlyPassed = new ArrayList<>();
        for (JsonNode r : baseResults) {
            if ("PASSED".equals(r.path("scoreConclusion").asText())) {
                String key = r.path("caseKey").asText();
                int idx = Integer.parseInt(key.substring(2));
                v2OnlyPassed.add(caseWithContains(key, "Question " + idx, "Expected-" + idx, "Expected-" + idx));
            }
        }
        assertThat(v2OnlyPassed.size()).isBetween(1, 9);
        importVersion(token, dsId, v2OnlyPassed);

        // Candidate removes all failing cases and passes 100% of remaining subset
        long candRunId = startAndAwaitRun(token, "del-cand", dsId, 2, goodProviderId, true, false, null);
        JsonNode diff = createDiff(token, "deleted-failing-cases-diff", baseRunId, candRunId);

        assertThat(diff.path("baseOnlyCases").asInt()).isEqualTo(10 - v2OnlyPassed.size());
        assertThat(diff.path("pairedCoverageRatio").asDouble()).isLessThan(1.0);
        // On comparable intersection, both base and candidate already passed 100%, so fairPassRateDelta == 0.0 (no fake jump!)
        assertThat(diff.path("fairPassRateDelta").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);

        long ruleId = createDiffGateRule(token, "strict-del-rule-" + System.nanoTime(), List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0),
                Map.of("metric", "PASS_RATE_DELTA", "operator", "GTE", "threshold", 0)));

        JsonNode gate = evaluateDiffGate(token, ruleId, diff.path("id").asLong());
        assertThat(gate.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(triggerMessages(gate)).anySatisfy(msg -> assertThat(msg).contains("覆盖率"));
    }

    @Test
    void blocksSameCaseKeyWithChangedCaseHash() throws Exception {
        String token = loginAsAdmin();
        long goodProviderId = createMockProvider(token, "strict-hash-good-" + System.nanoTime(), "mock-good", 1);

        long dsId = createDataset(token, "strict-hash-ds-" + System.nanoTime());
        importVersion(token, dsId, List.of(
                caseWithContains("c-1", "Original Q1", "Ans1", "Ans1"),
                caseWithContains("c-2", "Original Q2", "Ans2", "Ans2")));
        // v2 keeps same keys, mutates c-2 prompt/reference (case_hash changes!)
        importVersion(token, dsId, List.of(
                caseWithContains("c-1", "Original Q1", "Ans1", "Ans1"),
                caseWithContains("c-2", "Mutated Q2", "MutatedAns2", "MutatedAns2")));

        long baseRunId = startAndAwaitRun(token, "hash-base", dsId, 1, goodProviderId, true, false, null);
        long candRunId = startAndAwaitRun(token, "hash-cand", dsId, 2, goodProviderId, true, false, null);
        JsonNode diff = createDiff(token, "hash-changed-diff", baseRunId, candRunId);

        assertThat(diff.path("alignedCases").asInt()).isEqualTo(2);
        assertThat(diff.path("fairAlignedCases").asInt()).isEqualTo(1);
        assertThat(diff.path("unfairCases").asInt()).isEqualTo(1);
        assertThat(diff.path("pairedCoverageRatio").asDouble()).isEqualTo(0.5);

        long ruleId = createDiffGateRule(token, "strict-hash-rule-" + System.nanoTime(), List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0)));

        JsonNode gate = evaluateDiffGate(token, ruleId, diff.path("id").asLong());
        assertThat(gate.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(triggerMessages(gate)).anySatisfy(msg -> assertThat(msg).contains("覆盖率"));
    }

    @Test
    void blocksIncompatibleScoringConfigurationBetweenBaseAndCandidate() throws Exception {
        String token = loginAsAdmin();
        long goodProviderId = createMockProvider(token, "strict-cfg-good-" + System.nanoTime(), "mock-good", 1);

        long dsId = createDataset(token, "strict-cfg-ds-" + System.nanoTime());
        importVersion(token, dsId, List.of(
                caseWithContains("s-1", "Q1", "A1", "A1"),
                caseWithContains("s-2", "Q2", "A2", "A2")));

        // Base: rule-only; Candidate: rule + LLM Judge
        long baseRunId = startAndAwaitRun(token, "cfg-base-rule", dsId, 1, goodProviderId, true, false, null);
        long candRunId = startAndAwaitRun(token, "cfg-cand-judge", dsId, 1, goodProviderId, true, true, goodProviderId);
        JsonNode diff = createDiff(token, "incompatible-scoring-diff", baseRunId, candRunId);

        assertThat(diff.path("scoringConfigCompatible").asBoolean()).isFalse();
        assertThat(diff.path("scoringCompatibilityReason").asText()).isNotBlank();

        long ruleId = createDiffGateRule(token, "strict-cfg-rule-" + System.nanoTime(), List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0),
                Map.of("metric", "PASS_RATE_DELTA", "operator", "GTE", "threshold", 0)));

        JsonNode gate = evaluateDiffGate(token, ruleId, diff.path("id").asLong());
        assertThat(gate.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(triggerMessages(gate)).anySatisfy(msg -> assertThat(msg).contains("评分配置"));
    }

    @Test
    void passesCompletelyFairCompatibleDiffWithZeroRegressionsAndSupportsLegacyReports() throws Exception {
        String token = loginAsAdmin();
        long goodProviderId = createMockProvider(token, "strict-ok-good-" + System.nanoTime(), "mock-good", 1);

        long dsId = createDataset(token, "strict-ok-ds-" + System.nanoTime());
        importVersion(token, dsId, List.of(
                caseWithContains("ok-1", "Q1", "A1", "A1"),
                caseWithContains("ok-2", "Q2", "A2", "A2")));

        long baseRunId = startAndAwaitRun(token, "ok-base", dsId, 1, goodProviderId, true, false, null);
        long candRunId = startAndAwaitRun(token, "ok-cand", dsId, 1, goodProviderId, true, false, null);
        JsonNode diff = createDiff(token, "completely-fair-diff", baseRunId, candRunId);

        assertThat(diff.path("alignedCases").asInt()).isEqualTo(2);
        assertThat(diff.path("fairAlignedCases").asInt()).isEqualTo(2);
        assertThat(diff.path("unfairCases").asInt()).isEqualTo(0);
        assertThat(diff.path("pairedCoverageRatio").asDouble()).isEqualTo(1.0);
        assertThat(diff.path("scoringConfigCompatible").asBoolean()).isTrue();
        assertThat(diff.path("fairPassRateDelta").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);

        long ruleId = createDiffGateRule(token, "strict-ok-rule-" + System.nanoTime(), List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0),
                Map.of("metric", "UNFAIR_CASES", "operator", "LTE", "threshold", 0),
                Map.of("metric", "PASS_RATE_DELTA", "operator", "GTE", "threshold", 0)));

        JsonNode gate = evaluateDiffGate(token, ruleId, diff.path("id").asLong());
        assertThat(gate.path("status").asText()).isEqualTo("PASSED");
        assertThat(gate.path("failedChecks").asInt()).isEqualTo(0);

        // Legacy report compatibility: report created before summaryJson contained comparability fields
        EvalDiffReportEntity legacyFair = new EvalDiffReportEntity();
        legacyFair.setName("legacy-fair-report");
        legacyFair.setBaseRunId(baseRunId);
        legacyFair.setCandidateRunId(candRunId);
        legacyFair.setBaseRunNameSnapshot("ok-base");
        legacyFair.setCandidateRunNameSnapshot("ok-cand");
        legacyFair.setThresholdsJson("{}");
        legacyFair.setAlignedCases(2);
        legacyFair.setFairAlignedCases(2);
        legacyFair.setUnfairCases(0);
        legacyFair.setBaseOnlyCases(0);
        legacyFair.setCandidateOnlyCases(0);
        legacyFair.setFunctionalRegressions(0);
        legacyFair.setQualityRegressions(0);
        legacyFair.setPerformanceRegressions(0);
        legacyFair.setCostRegressions(0);
        legacyFair.setReliabilityRegressions(0);
        legacyFair.setBasePassRate(BigDecimal.ONE);
        legacyFair.setCandidatePassRate(BigDecimal.ONE);
        legacyFair.setPassRateDelta(BigDecimal.ZERO);
        legacyFair.setSummaryJson("{\"evaluatorDeltas\":[]}");
        legacyFair.setCreatedAt(LocalDateTime.now());
        diffReportMapper.insert(legacyFair);

        JsonNode legacyGate = evaluateDiffGate(token, ruleId, legacyFair.getId());
        assertThat(legacyGate.path("status").asText()).isEqualTo("PASSED");
    }

    private List<String> triggerMessages(JsonNode gate) {
        List<String> msgs = new ArrayList<>();
        for (JsonNode t : gate.path("triggers")) {
            msgs.add(t.path("message").asText());
        }
        return msgs;
    }

    private Map<String, Object> caseWithContains(String key, String question, String refAnswer, String expected) {
        return Map.of(
                "case_key", key,
                "input", Map.of("question", question),
                "reference_answer", refAnswer,
                "assertions", List.of(Map.of("type", "contains", "expected", expected)));
    }

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private long createMockProvider(String token, String name, String profile, int seed) throws Exception {
        String mockCfg = objectMapper.writeValueAsString(Map.of("profile", profile, "seed", seed, "latencyMs", 0));
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "providerType", "MOCK",
                                "defaultModel", profile,
                                "mockConfigJson", mockCfg))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long createDataset(String token, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/datasets")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "strict gate test"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private void importVersion(String token, long datasetId, List<Map<String, Object>> cases) throws Exception {
        Map<String, Object> body = Map.of(
                "format", "JSON",
                "content", objectMapper.writeValueAsString(cases),
                "note", "test import");
        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private long startAndAwaitRun(
            String token, String name, long datasetId, int versionNo, long providerId,
            boolean ruleEval, boolean judgeEval, Long judgeProviderId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("userPromptTemplate", "{{question}}");
        body.put("concurrency", 4);
        body.put("maxAttempts", 1);
        body.put("rateLimitPerSec", 200.0);
        body.put("rateLimitBurst", 200);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval && judgeProviderId != null) {
            body.put("judgeProviderId", judgeProviderId);
            body.put("judgePassMinRawScore", 4);
        }
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();

        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            JsonNode d = getJson(token, "/api/runs/" + runId);
            String st = d.path("status").asText();
            if ("COMPLETED".equals(st) || "PARTIAL_FAILED".equals(st) || "FAILED".equals(st)) {
                return runId;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Run timed out: " + runId);
    }

    private JsonNode createDiff(String token, String name, long baseRunId, long candRunId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "baseRunId", baseRunId,
                                "candidateRunId", candRunId))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }

    private long createDiffGateRule(String token, String name, List<Map<String, Object>> conditions) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/gates/rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "scope", "DIFF",
                                "enabled", true,
                                "conditions", conditions))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private JsonNode evaluateDiffGate(String token, long ruleId, long diffId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", ruleId,
                                "scope", "DIFF",
                                "targetId", diffId))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }

    private JsonNode getJson(String token, String path) throws Exception {
        MvcResult res = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
