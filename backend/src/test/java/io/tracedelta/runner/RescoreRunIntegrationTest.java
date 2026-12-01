package io.tracedelta.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.target.PromptTarget;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RescoreRunIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunMapper evalRunMapper;

    @Autowired
    private EvalResultMapper evalResultMapper;

    @MockitoSpyBean
    private PromptTarget promptTarget;

    @Test
    void rescoresHistoricalOutputsWithZeroTargetCallsKeepsSourceImmutableAndWorksWithDiffAndGate() throws Exception {
        String token = loginAsAdmin();
        String jsonl = """
                {"case_key":"rs-01","input":{"question":"Q1"},"reference_answer":"{\\"answer\\":\\"alpha\\"}","assertions":[{"type":"json_valid"},{"type":"contains","expected":"alpha"}]}
                {"case_key":"rs-02","input":{"question":"Q2"},"reference_answer":"{\\"answer\\":\\"beta\\"}","assertions":[{"type":"json_valid"},{"type":"contains","expected":"beta"}]}
                {"case_key":"rs-03","input":{"question":"Q3"},"reference_answer":"{\\"answer\\":\\"gamma\\"}","assertions":[{"type":"json_valid"},{"type":"contains","expected":"gamma"}]}
                """;
        long datasetId = createDatasetWithVersion(token, "rescore-ds-" + System.nanoTime(), jsonl);
        long goodProvider = createMockProvider(token, "rescore-good-" + System.nanoTime(), "mock-good");

        // 1. Standard source run with ruleEvalEnabled=false -> UNSCORED
        long sourceRunId = startAndAwaitStandardRun(token, "source-unscored", datasetId, goodProvider, false);
        mockMvc.perform(get("/api/runs/" + sourceRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.scoredCases").value(0));

        // Clear spy invocations so we strictly assert ZERO target calls during rescore
        clearInvocations(promptTarget);

        // 2. Reject invalid rescore (both ruleEvalEnabled and llmJudgeEnabled false)
        mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleEvalEnabled", false,
                                "llmJudgeEnabled", false))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // 3. L2 Rule-only Rescore -> 0 target calls, $0.00 cost, 100% pass rate
        MvcResult rescoreCreate = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "L2 rule rescore",
                                "ruleEvalEnabled", true,
                                "llmJudgeEnabled", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runType").value("RESCORE"))
                .andExpect(jsonPath("$.data.sourceRunId").value(sourceRunId))
                .andReturn();
        long rescoreRunId = objectMapper.readTree(rescoreCreate.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        awaitTerminal(token, rescoreRunId);

        verify(promptTarget, never()).execute(any());

        MvcResult rescoreDetailRes = mockMvc.perform(get("/api/runs/" + rescoreRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.runType").value("RESCORE"))
                .andExpect(jsonPath("$.data.sourceRunId").value(sourceRunId))
                .andExpect(jsonPath("$.data.passedCases").value(3))
                .andExpect(jsonPath("$.data.totalInputTokens").value(0))
                .andExpect(jsonPath("$.data.totalOutputTokens").value(0))
                .andReturn();
        JsonNode rescoreDetail = objectMapper.readTree(rescoreDetailRes.getResponse().getContentAsString()).path("data");
        assertThat(rescoreDetail.path("totalCostUsd").decimalValue()).isEqualByComparingTo("0");
        assertThat(rescoreDetail.path("passRate").decimalValue()).isEqualByComparingTo("1.0000");

        // Source run stays strictly immutable
        mockMvc.perform(get("/api/runs/" + sourceRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scoredCases").value(0));

        // 4. L2 Rescore with LLM Judge -> still 0 target calls, both rule + llm_judge scores
        MvcResult judgeRescoreCreate = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "L2 judge rescore",
                                "ruleEvalEnabled", true,
                                "llmJudgeEnabled", true,
                                "judgeProviderId", goodProvider,
                                "judgePassMinRawScore", 4))))
                .andExpect(status().isOk())
                .andReturn();
        long judgeRescoreId = objectMapper.readTree(judgeRescoreCreate.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        awaitTerminal(token, judgeRescoreId);

        verify(promptTarget, never()).execute(any());
        mockMvc.perform(get("/api/runs/" + judgeRescoreId + "/score-breakdown")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3)); // contains, json_valid, llm_judge

        // 5. Diff and Quality Gate treat RESCORE runs identically to standard runs
        MvcResult diffRes = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "source vs rescore",
                                "baseRunId", sourceRunId,
                                "candidateRunId", rescoreRunId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alignedCases").value(3))
                .andReturn();
        long diffId = objectMapper.readTree(diffRes.getResponse().getContentAsString()).path("data").path("id").asLong();

        MvcResult ruleRes = mockMvc.perform(post("/api/gates/rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "rescore-gate-" + System.nanoTime(),
                                "scope", "RUN",
                                "enabled", true,
                                "conditions", List.of(Map.of(
                                        "metric", "PASS_RATE", "operator", "GTE", "threshold", 0.90))))))
                .andExpect(status().isOk())
                .andReturn();
        long ruleId = objectMapper.readTree(ruleRes.getResponse().getContentAsString()).path("data").path("id").asLong();

        mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", ruleId,
                                "scope", "RUN",
                                "targetId", rescoreRunId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSED"));

        // 6. Source run with EXEC_FAILED preserves EXEC_FAILED without retrying
        EvalResultEntity oneResult = evalResultMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EvalResultEntity>()
                        .eq(EvalResultEntity::getRunId, sourceRunId)).get(0);
        oneResult.setStatus(EvalResultStatus.EXEC_FAILED.name());
        oneResult.setErrorType("TIMEOUT");
        evalResultMapper.updateById(oneResult);

        MvcResult partialRescoreCreate = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "L2 partial rescore",
                                "ruleEvalEnabled", true,
                                "llmJudgeEnabled", false))))
                .andExpect(status().isOk())
                .andReturn();
        long partialRescoreId = objectMapper.readTree(partialRescoreCreate.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        awaitTerminal(token, partialRescoreId);

        mockMvc.perform(get("/api/runs/" + partialRescoreId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PARTIAL_FAILED"))
                .andExpect(jsonPath("$.data.succeededCases").value(2))
                .andExpect(jsonPath("$.data.failedCases").value(1));
        verify(promptTarget, never()).execute(any());

        // 7. Reject rescore on non-terminal run
        EvalRunEntity runningRun = insertRunningStub();
        mockMvc.perform(post("/api/runs/" + runningRun.getId() + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ruleEvalEnabled\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        evalRunMapper.deleteById(runningRun.getId());

        // Cleanup
        mockMvc.perform(delete("/api/diffs/" + diffId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + partialRescoreId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + judgeRescoreId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + rescoreRunId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + sourceRunId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/gates/rules/" + ruleId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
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
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "rescore test"))))
                .andExpect(status().isOk())
                .andReturn();
        long datasetId = objectMapper.readTree(dsRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("format", "JSONL", "content", jsonl, "note", "v1"))))
                .andExpect(status().isOk());
        return datasetId;
    }

    private long createMockProvider(String token, String name, String profile) throws Exception {
        String mockCfg = objectMapper.writeValueAsString(Map.of("profile", profile, "seed", 1, "latencyMs", 0));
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

    private long startAndAwaitStandardRun(
            String token, String name, long datasetId, long providerId, boolean ruleEvalEnabled) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", 1);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("userPromptTemplate", "{{question}}");
        body.put("concurrency", 4);
        body.put("rateLimitPerSec", 200.0);
        body.put("rateLimitBurst", 200);
        body.put("ruleEvalEnabled", ruleEvalEnabled);

        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(token, runId);
        return runId;
    }

    private void awaitTerminal(String token, long runId) throws Exception {
        long deadline = System.currentTimeMillis() + 15000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult poll = mockMvc.perform(get("/api/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            String st = objectMapper.readTree(poll.getResponse().getContentAsString()).path("data").path("status").asText();
            if ("COMPLETED".equals(st) || "PARTIAL_FAILED".equals(st) || "FAILED".equals(st) || "CANCELLED".equals(st)) {
                return;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("Run did not reach terminal state in time: " + runId);
    }

    private EvalRunEntity insertRunningStub() {
        LocalDateTime now = LocalDateTime.now();
        EvalRunEntity run = new EvalRunEntity();
        run.setName("running-rescore-stub");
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
