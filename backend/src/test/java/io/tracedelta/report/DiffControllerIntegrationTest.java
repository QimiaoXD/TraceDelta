package io.tracedelta.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class DiffControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunMapper evalRunMapper;

    @Autowired
    private EvalDiffReportMapper diffReportMapper;

    @Autowired
    private EvalDiffCaseMapper diffCaseMapper;

    @Test
    void createsFiveDimDiffBetweenMockGoodAndMockSloppyWithSpanDiagnosticsAndFilters() throws Exception {
        String token = loginAsAdmin();
        StringBuilder jsonl = new StringBuilder();
        for (int i = 1; i <= 8; i++) {
            jsonl.append(String.format(
                    "{\"case_key\":\"df-%02d\",\"input\":{\"question\":\"Q%d\"},\"reference_answer\":\"{\\\"answer\\\":\\\"val-%d\\\"}\","
                            + "\"assertions\":[{\"type\":\"json_valid\"},{\"type\":\"contains\",\"expected\":\"val-%d\"}]}\n",
                    i, i, i, i));
        }
        long datasetId = createDatasetWithVersion(token, "diff-sloppy-ds", jsonl.toString());
        long goodProvider = createMockProvider(token, "diff-mock-good", "mock-good", 7, 0);
        long sloppyProvider = createMockProvider(token, "diff-mock-sloppy", "mock-sloppy", 7, 0);

        long baseRunId = startAndAwaitRun(token, "base-good", datasetId, 1, goodProvider);
        long candRunId = startAndAwaitRun(token, "cand-sloppy", datasetId, 1, sloppyProvider);

        MvcResult diffRes = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "good vs sloppy",
                                "baseRunId", baseRunId,
                                "candidateRunId", candRunId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn();

        JsonNode diff = objectMapper.readTree(diffRes.getResponse().getContentAsString()).path("data");
        long diffId = diff.path("id").asLong();
        assertThat(diff.path("alignedCases").asInt()).isEqualTo(8);
        assertThat(diff.path("unfairCases").asInt()).isEqualTo(0);
        assertThat(diff.path("functionalRegressions").asInt()).isGreaterThan(0);
        assertThat(diff.path("qualityRegressions").asInt()).isGreaterThan(0);
        assertThat(diff.path("evaluatorDeltas").size()).isEqualTo(2);

        // List endpoint returns created diff
        mockMvc.perform(get("/api/diffs").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(diffId));

        // Filter regressed functional cases and verify diagnostic clue + trace links
        MvcResult casesRes = mockMvc.perform(get("/api/diffs/" + diffId + "/cases")
                        .header("Authorization", "Bearer " + token)
                        .param("dimension", "FUNCTIONAL")
                        .param("onlyRegressed", "true"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode regCases = objectMapper.readTree(casesRes.getResponse().getContentAsString()).path("data");
        assertThat(regCases.size()).isEqualTo(diff.path("functionalRegressions").asInt());
        JsonNode firstReg = regCases.get(0);
        assertThat(firstReg.path("baseTraceId").asText()).hasSize(32);
        assertThat(firstReg.path("candidateTraceId").asText()).hasSize(32);
        assertThat(firstReg.path("diagnostics").path("clues").toString()).contains("FIRST_FAILED_ASSERTION");

        // Delete diff cleanly
        mockMvc.perform(delete("/api/diffs/" + diffId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/diffs/" + diffId).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void detectsPerformanceRegressionFairnessMismatchGuardrailsAndRunCascadeDelete() throws Exception {
        String token = loginAsAdmin();
        String v1Jsonl = """
                {"case_key":"f-1","input":{"question":"Q1"},"reference_answer":"ok-1","assertions":[{"type":"contains","expected":"ok-1"}]}
                {"case_key":"f-2","input":{"question":"Q2"},"reference_answer":"ok-2","assertions":[{"type":"contains","expected":"ok-2"}]}
                """;
        String v2Jsonl = """
                {"case_key":"f-1","input":{"question":"Q1-modified"},"reference_answer":"ok-1","assertions":[{"type":"contains","expected":"ok-1"}]}
                {"case_key":"f-3","input":{"question":"Q3"},"reference_answer":"ok-3","assertions":[{"type":"contains","expected":"ok-3"}]}
                """;
        long datasetId = createDatasetWithVersion(token, "diff-fairness-ds", v1Jsonl);
        importVersion(token, datasetId, v2Jsonl, "v2");

        long fastProvider = createMockProvider(token, "diff-fast-mock", "mock-good", 1, 0);
        long slowProvider = createMockProvider(token, "diff-slow-mock", "mock-slow", 1, 80);

        long runV1 = startAndAwaitRun(token, "fast-v1", datasetId, 1, fastProvider);
        long runV2 = startAndAwaitRun(token, "slow-v2", datasetId, 2, slowProvider);

        // Guardrail: self-diff returns 400
        mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "baseRunId", runV1,
                                "candidateRunId", runV1))))
                .andExpect(status().isBadRequest());

        // Guardrail: non-terminal run returns 409
        EvalRunEntity runningRun = insertRunningRun("non-terminal-run");
        mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "baseRunId", runV1,
                                "candidateRunId", runningRun.getId()))))
                .andExpect(status().isConflict());

        // Create diff with custom latencyMinDeltaMs=40 so 80ms mock-slow triggers performance regression
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("baseRunId", runV1);
        req.put("candidateRunId", runV2);
        req.put("thresholds", Map.of("latencyMinDeltaMs", 40));

        MvcResult diffRes = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode diff = objectMapper.readTree(diffRes.getResponse().getContentAsString()).path("data");
        long diffId = diff.path("id").asLong();

        assertThat(diff.path("alignedCases").asInt()).isEqualTo(1);
        assertThat(diff.path("unfairCases").asInt()).isEqualTo(1);
        assertThat(diff.path("baseOnlyCases").asInt()).isEqualTo(1);
        assertThat(diff.path("candidateOnlyCases").asInt()).isEqualTo(1);
        assertThat(diff.path("performanceRegressions").asInt()).isEqualTo(1);

        // Check aligned case has CASE_HASH_CHANGED + LLM_CALL latency clue
        MvcResult alignedRes = mockMvc.perform(get("/api/diffs/" + diffId + "/cases")
                        .header("Authorization", "Bearer " + token)
                        .param("alignment", "ALIGNED"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode alignedCases = objectMapper.readTree(alignedRes.getResponse().getContentAsString()).path("data");
        assertThat(alignedCases).hasSize(1);
        assertThat(alignedCases.get(0).path("fairComparison").asBoolean()).isFalse();
        assertThat(alignedCases.get(0).path("diagnostics").path("primaryStep").asText()).isEqualTo("LLM_CALL");
        assertThat(alignedCases.get(0).path("diagnostics").path("clues").toString()).contains("CASE_HASH_CHANGED");

        // Deleting baseRun cascades deletion of dependent diff report & cases
        mockMvc.perform(delete("/api/runs/" + runV1).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(diffReportMapper.selectById(diffId)).isNull();
        assertThat(diffCaseMapper.deleteByDiffId(diffId)).isEqualTo(0);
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
        MvcResult createRes = mockMvc.perform(post("/api/datasets")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "diff test"))))
                .andExpect(status().isOk())
                .andReturn();
        long datasetId = objectMapper.readTree(createRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        importVersion(token, datasetId, jsonl, "v1");
        return datasetId;
    }

    private void importVersion(String token, long datasetId, String jsonl, String note) throws Exception {
        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("format", "JSONL", "content", jsonl, "note", note))))
                .andExpect(status().isOk());
    }

    private long createMockProvider(String token, String name, String profile, long seed, long latencyMs) throws Exception {
        String mockCfg = String.format("{\"profile\":\"%s\",\"seed\":%d,\"latencyMs\":%d}", profile, seed, latencyMs);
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

    private long startAndAwaitRun(String token, String name, long datasetId, int versionNo, long providerId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "datasetId", datasetId,
                                "datasetVersionNo", versionNo,
                                "providerId", providerId,
                                "concurrency", 4,
                                "maxAttempts", 2,
                                "ruleEvalEnabled", true))))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult poll = mockMvc.perform(get("/api/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            String status = objectMapper.readTree(poll.getResponse().getContentAsString())
                    .path("data").path("status").asText();
            if (!"PENDING".equals(status) && !"RUNNING".equals(status)) {
                return runId;
            }
            Thread.sleep(30L);
        }
        throw new AssertionError("Run did not terminate in time: " + runId);
    }

    private EvalRunEntity insertRunningRun(String name) {
        LocalDateTime now = LocalDateTime.now();
        EvalRunEntity r = new EvalRunEntity();
        r.setName(name);
        r.setRunType(EvalRunType.STANDARD.name());
        r.setStatus(EvalRunStatus.RUNNING.name());
        r.setDatasetId(1L);
        r.setDatasetVersionId(1L);
        r.setDatasetNameSnapshot("ds");
        r.setDatasetVersionNo(1);
        r.setTargetType("PROMPT");
        r.setProviderId(1L);
        r.setProviderNameSnapshot("mock");
        r.setModelSnapshot("mock-good");
        r.setTargetConfigSnapshotJson("{}");
        r.setConcurrency(2);
        r.setMaxAttempts(2);
        r.setRequestTimeoutMs(10000L);
        r.setRateLimitPerSec(10.0);
        r.setRateLimitBurst(10);
        r.setRetryBaseDelayMs(100L);
        r.setRetryMaxDelayMs(500L);
        r.setTotalCases(1);
        r.setCompletedCases(0);
        r.setSucceededCases(0);
        r.setFailedCases(0);
        r.setSkippedCases(0);
        r.setTotalInputTokens(0L);
        r.setTotalOutputTokens(0L);
        r.setTotalCostUsd(BigDecimal.ZERO);
        r.setBudgetExceeded(false);
        r.setInterruptedAttemptCount(0);
        r.setRateLimitDegraded(false);
        r.setCancelRequested(false);
        r.setTraceIncomplete(false);
        r.setTraceDroppedCount(0);
        r.setRuleEvalEnabled(true);
        r.setScoredCases(0);
        r.setPassedCases(0);
        r.setScoreFailedCases(0);
        r.setUnscoredCases(0);
        r.setCreatedAt(now);
        r.setUpdatedAt(now);
        evalRunMapper.insert(r);
        return r;
    }
}
