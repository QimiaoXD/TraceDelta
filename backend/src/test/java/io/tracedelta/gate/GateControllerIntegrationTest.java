package io.tracedelta.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalRunMapper;
import io.tracedelta.runner.EvalRunStatus;
import io.tracedelta.runner.EvalRunType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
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
class GateControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunMapper evalRunMapper;

    @Autowired
    private GateResultMapper gateResultMapper;

    @Test
    void crudRulesEvaluatesRunAndDiffGatesPreservesSnapshotsAndCascadesOnDelete() throws Exception {
        String token = loginAsAdmin();

        // 1. Reject scope-metric mismatch
        mockMvc.perform(post("/api/gates/rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "invalid-scope-rule-" + System.nanoTime(),
                                "scope", "RUN",
                                "enabled", true,
                                "conditions", List.of(Map.of(
                                        "metric", "FUNCTIONAL_REGRESSIONS",
                                        "operator", "LTE",
                                        "threshold", 0))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // 2. Create RUN and DIFF gate rules
        String runRuleName = "run-pass-gate-" + System.nanoTime();
        long runRuleId = createGateRule(token, runRuleName, "RUN", List.of(
                Map.of("metric", "PASS_RATE", "operator", "GTE", "threshold", 0.90),
                Map.of("metric", "EXEC_FAILURE_RATE", "operator", "LTE", "threshold", 0.05)));

        String diffRuleName = "diff-zero-func-reg-" + System.nanoTime();
        long diffRuleId = createGateRule(token, diffRuleName, "DIFF", List.of(
                Map.of("metric", "FUNCTIONAL_REGRESSIONS", "operator", "LTE", "threshold", 0)));

        // 3. Create dataset + good/sloppy runs
        StringBuilder jsonl = new StringBuilder();
        for (int i = 1; i <= 10; i++) {
            jsonl.append(String.format(
                    "{\"case_key\":\"gt-%02d\",\"input\":{\"question\":\"Q%d\"},\"reference_answer\":\"{\\\"answer\\\":\\\"ok-%d\\\"}\","
                            + "\"assertions\":[{\"type\":\"json_valid\"},{\"type\":\"contains\",\"expected\":\"ok-%d\"}]}\n",
                    i, i, i, i));
        }
        long datasetId = createDatasetWithVersion(token, "gate-ds-" + System.nanoTime(), jsonl.toString());
        long goodProvider = createMockProvider(token, "gate-good-" + System.nanoTime(), "mock-good", 7);
        long sloppyProvider = createMockProvider(token, "gate-sloppy-" + System.nanoTime(), "mock-sloppy", 7);

        long goodRunId = startAndAwaitRun(token, "gate-good-run", datasetId, 1, goodProvider);
        long sloppyRunId = startAndAwaitRun(token, "gate-sloppy-run", datasetId, 1, sloppyProvider);

        // 4. Evaluate RUN gate on goodRun -> PASSED, on sloppyRun -> BLOCKED
        MvcResult goodGateRes = mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", runRuleId,
                                "scope", "RUN",
                                "targetId", goodRunId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSED"))
                .andExpect(jsonPath("$.data.totalChecks").value(2))
                .andReturn();
        long goodGateResultId = objectMapper.readTree(goodGateRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", runRuleId,
                                "scope", "RUN",
                                "targetId", sloppyRunId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("BLOCKED"));

        // 5. Update rule afterwards -> historical GateResult snapshot MUST remain untouched
        mockMvc.perform(put("/api/gates/rules/" + runRuleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", runRuleName + "-v2",
                                "scope", "RUN",
                                "enabled", true,
                                "conditions", List.of(Map.of(
                                        "metric", "PASS_RATE",
                                        "operator", "GTE",
                                        "threshold", 1.00))))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/gates/results/" + goodGateResultId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gateRuleNameSnapshot").value(runRuleName))
                .andExpect(jsonPath("$.data.status").value("PASSED"))
                .andExpect(jsonPath("$.data.ruleSnapshot.length()").value(2));

        // 6. Create Diff with auto gateRuleId -> automatically persists BLOCKED DIFF GateResult
        MvcResult diffRes = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "gate-auto-diff",
                                "baseRunId", goodRunId,
                                "candidateRunId", sloppyRunId,
                                "gateRuleId", diffRuleId))))
                .andExpect(status().isOk())
                .andReturn();
        long diffId = objectMapper.readTree(diffRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(get("/api/gates/results")
                        .param("scope", "DIFF")
                        .param("targetId", String.valueOf(diffId))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("BLOCKED"));

        // 7. Reject evaluating RUN gate against non-terminal run
        EvalRunEntity runningRun = insertRunningStubRun();
        mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", runRuleId,
                                "scope", "RUN",
                                "targetId", runningRun.getId()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        evalRunMapper.deleteById(runningRun.getId());

        // 8. Cascade delete: deleting goodRun removes its RUN gate_result AND the dependent DIFF gate_result
        mockMvc.perform(delete("/api/runs/" + goodRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.RUN.name(), goodRunId)).isEmpty();
        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.DIFF.name(), diffId)).isEmpty();
        assertThat(gateResultMapper.findByScopeAndTargetOrdered(GateScope.RUN.name(), sloppyRunId)).hasSize(1);

        // Cleanup remaining test entities
        mockMvc.perform(delete("/api/runs/" + sloppyRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/gates/rules/" + runRuleId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/gates/rules/" + diffRuleId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private long createGateRule(String token, String name, String scope, List<Map<String, Object>> conditions)
            throws Exception {
        MvcResult res = mockMvc.perform(post("/api/gates/rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "description", "Integration test rule",
                                "scope", scope,
                                "enabled", true,
                                "conditions", conditions))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private long createDatasetWithVersion(String token, String name, String jsonl) throws Exception {
        MvcResult dsRes = mockMvc.perform(post("/api/datasets")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "gate test"))))
                .andExpect(status().isOk())
                .andReturn();
        long datasetId = objectMapper.readTree(dsRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "format", "JSONL",
                                "content", jsonl,
                                "note", "v1"))))
                .andExpect(status().isOk());
        return datasetId;
    }

    private long createMockProvider(String token, String name, String profile, long seed) throws Exception {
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

    private long startAndAwaitRun(String token, String name, long datasetId, int versionNo, long providerId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("userPromptTemplate", "{{question}}");
        body.put("concurrency", 4);
        body.put("rateLimitPerSec", 200.0);
        body.put("rateLimitBurst", 200);
        body.put("ruleEvalEnabled", true);

        MvcResult createRes = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(createRes.getResponse().getContentAsString()).path("data").path("id").asLong();

        long deadline = System.currentTimeMillis() + 15000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult poll = mockMvc.perform(get("/api/runs/" + runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            String st = objectMapper.readTree(poll.getResponse().getContentAsString())
                    .path("data").path("status").asText();
            if ("COMPLETED".equals(st) || "PARTIAL_FAILED".equals(st) || "FAILED".equals(st)) {
                return runId;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("Run did not complete in time: " + runId);
    }

    private EvalRunEntity insertRunningStubRun() {
        LocalDateTime now = LocalDateTime.now();
        EvalRunEntity run = new EvalRunEntity();
        run.setName("running-gate-stub");
        run.setRunType(EvalRunType.STANDARD.name());
        run.setStatus(EvalRunStatus.RUNNING.name());
        run.setDatasetId(1L);
        run.setDatasetVersionId(1L);
        run.setDatasetNameSnapshot("ds");
        run.setDatasetVersionNo(1);
        run.setTargetType("PROMPT");
        run.setProviderNameSnapshot("mock");
        run.setModelSnapshot("mock-good");
        run.setTargetConfigSnapshotJson("{}");
        run.setConcurrency(1);
        run.setMaxAttempts(1);
        run.setRequestTimeoutMs(5000L);
        run.setRateLimitPerSec(10.0);
        run.setRateLimitBurst(10);
        run.setRetryBaseDelayMs(100L);
        run.setRetryMaxDelayMs(1000L);
        run.setTotalCases(1);
        run.setCompletedCases(0);
        run.setSucceededCases(0);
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
        run.setLlmJudgeEnabled(false);
        run.setScoredCases(0);
        run.setPassedCases(0);
        run.setScoreFailedCases(0);
        run.setUnscoredCases(0);
        run.setCreatedAt(now);
        run.setUpdatedAt(now);
        evalRunMapper.insert(run);
        return run;
    }
}
