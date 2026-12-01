package io.tracedelta.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.rag.EmbeddingClient;
import io.tracedelta.rag.OpenAiCompatibleEmbeddingClient;
import io.tracedelta.target.CaseSnapshot;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.target.TargetType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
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
class UsageAccountingAndCostGateTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunMapper runMapper;

    @Autowired
    private EvalResultMapper resultMapper;

    @Autowired
    private EvalAttemptMapper attemptMapper;

    @Autowired
    private EvalUsageRecordMapper usageRecordMapper;

    @Autowired
    private EvalRecoveryService recoveryService;

    @Autowired
    private EvalRunService evalRunService;

    @Autowired
    private OpenAiCompatibleEmbeddingClient embeddingClient;

    @Test
    void accountsTargetPlusJudgeAndSupportsRuleOnlyAndJudgeRescore() throws Exception {
        String token = loginAsAdmin();
        String pricing = "{\"inputPer1k\":0.01,\"outputPer1k\":0.02}";
        long targetProviderId = createMockProvider(token, "acct-target-" + System.nanoTime(), "mock-good", pricing, 0.0);
        long judgeProviderId = createMockProvider(token, "acct-judge-" + System.nanoTime(), "mock-good", pricing, 0.0);

        long dsId = createDataset(token, "acct-ds-" + System.nanoTime());
        importVersion(token, dsId, List.of(
                caseWithContains("u-1", "What is Java 21 virtual thread?", "Java 21 virtual threads reduce OS thread overhead", "virtual threads"),
                caseWithContains("u-2", "What is Redis Lua token bucket?", "Redis Lua executes token bucket atomically", "token bucket")));

        // 1. Standard run with both rule eval + LLM Judge
        long runId = startAndAwaitRun(token, "acct-std-judge", dsId, 1, targetProviderId, true, true, judgeProviderId, 1);
        JsonNode run = getJson(token, "/api/runs/" + runId);

        long targetIn = run.path("targetInputTokens").asLong();
        long targetOut = run.path("targetOutputTokens").asLong();
        long judgeIn = run.path("judgeInputTokens").asLong();
        long judgeOut = run.path("judgeOutputTokens").asLong();
        long totalIn = run.path("totalInputTokens").asLong();
        long totalOut = run.path("totalOutputTokens").asLong();

        assertThat(targetIn).isGreaterThan(0);
        assertThat(targetOut).isGreaterThan(0);
        assertThat(judgeIn).isGreaterThan(0);
        assertThat(judgeOut).isGreaterThan(0);
        assertThat(totalIn).isEqualTo(targetIn + judgeIn);
        assertThat(totalOut).isEqualTo(targetOut + judgeOut);

        BigDecimal targetCost = run.path("targetCostUsd").decimalValue();
        BigDecimal judgeCost = run.path("judgeCostUsd").decimalValue();
        BigDecimal totalCost = run.path("totalCostUsd").decimalValue();
        assertThat(targetCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(judgeCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(totalCost).isEqualByComparingTo(targetCost.add(judgeCost));
        assertThat(run.path("costAccountingStatus").asText()).isEqualTo("ESTIMATED");

        // Verify per-case EvalResult also includes target + judge tokens
        JsonNode results = getJson(token, "/api/runs/" + runId + "/results");
        long sumCaseIn = 0L;
        long sumCaseOut = 0L;
        for (JsonNode r : results) {
            sumCaseIn += r.path("inputTokens").asLong();
            sumCaseOut += r.path("outputTokens").asLong();
            assertThat(r.path("costStatus").asText()).isEqualTo("ESTIMATED");
        }
        assertThat(sumCaseIn).isEqualTo(totalIn);
        assertThat(sumCaseOut).isEqualTo(totalOut);

        // 2. Pure rule RESCORE -> verified KNOWN_ZERO ($0, 0 tokens)
        long ruleRescoreId = startAndAwaitRescore(token, runId, "acct-rescore-rule", true, false, null);
        JsonNode ruleRescore = getJson(token, "/api/runs/" + ruleRescoreId);
        assertThat(ruleRescore.path("totalInputTokens").asLong()).isEqualTo(0L);
        assertThat(ruleRescore.path("totalOutputTokens").asLong()).isEqualTo(0L);
        assertThat(ruleRescore.path("totalCostUsd").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(ruleRescore.path("costAccountingStatus").asText()).isEqualTo("KNOWN_ZERO");

        // 3. Judge RESCORE -> target tokens 0, judge tokens > 0, total == judge
        long judgeRescoreId = startAndAwaitRescore(token, runId, "acct-rescore-judge", true, true, judgeProviderId);
        JsonNode judgeRescore = getJson(token, "/api/runs/" + judgeRescoreId);
        assertThat(judgeRescore.path("targetInputTokens").asLong()).isEqualTo(0L);
        assertThat(judgeRescore.path("targetOutputTokens").asLong()).isEqualTo(0L);
        assertThat(judgeRescore.path("judgeInputTokens").asLong()).isGreaterThan(0L);
        assertThat(judgeRescore.path("totalInputTokens").asLong()).isEqualTo(judgeRescore.path("judgeInputTokens").asLong());
        assertThat(judgeRescore.path("totalCostUsd").decimalValue()).isEqualByComparingTo(judgeRescore.path("judgeCostUsd").decimalValue());
        assertThat(judgeRescore.path("costAccountingStatus").asText()).isEqualTo("ESTIMATED");
    }

    @Test
    void recoveryBudgetIncludesPersistedJudgeUsageAndSkipsRemainingPendingCases() throws Exception {
        LocalDateTime now = LocalDateTime.now().minusMinutes(1);
        TargetConfigSnapshot snap = new TargetConfigSnapshot(
                TargetType.PROMPT, 801L, "rec-mock", ProviderType.MOCK,
                null, "mock-good", null, "{\"profile\":\"mock-good\",\"seed\":1,\"latencyMs\":0}", null, "{{question}}");

        EvalRunEntity run = new EvalRunEntity();
        run.setName("recovery-judge-budget");
        run.setRunType(EvalRunType.STANDARD.name());
        run.setStatus(EvalRunStatus.RUNNING.name());
        run.setDatasetId(1L);
        run.setDatasetVersionId(1L);
        run.setDatasetNameSnapshot("ds");
        run.setDatasetVersionNo(1);
        run.setTargetType(TargetType.PROMPT.name());
        run.setProviderId(801L);
        run.setProviderNameSnapshot("rec-mock");
        run.setModelSnapshot("mock-good");
        run.setTargetConfigSnapshotJson(objectMapper.writeValueAsString(snap));
        run.setConcurrency(2);
        run.setMaxAttempts(2);
        run.setRequestTimeoutMs(5000L);
        run.setRateLimitPerSec(500.0);
        run.setRateLimitBurst(500);
        run.setMaxTotalTokens(50L); // Target alone (20) is under 50, but Target (20) + Judge (35) = 55 >= 50!
        run.setRetryBaseDelayMs(10L);
        run.setRetryMaxDelayMs(50L);
        run.setTotalCases(2);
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
        run.setCreatedAt(now);
        run.setStartedAt(now);
        run.setUpdatedAt(now);
        runMapper.insert(run);

        EvalResultEntity c1 = seedResult(run.getId(), "rb-1", EvalResultStatus.EXEC_SUCCEEDED, 1);
        EvalResultEntity c2 = seedResult(run.getId(), "rb-2", EvalResultStatus.PENDING, 0);

        EvalAttemptEntity att = new EvalAttemptEntity();
        att.setRunId(run.getId());
        att.setEvalResultId(c1.getId());
        att.setCaseKey("rb-1");
        att.setAttemptNo(1);
        att.setStatus(EvalAttemptStatus.SUCCEEDED.name());
        att.setInputTokens(12);
        att.setOutputTokens(8);
        att.setEstimatedCostUsd(BigDecimal.ZERO);
        att.setStartedAt(now);
        att.setFinishedAt(now);
        attemptMapper.insert(att);

        // Persist TARGET (20) + JUDGE (35) in eval_usage_record
        insertUsage(run.getId(), c1.getId(), "rb-1", 1, UsageCategory.TARGET, 12, 8, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO);
        insertUsage(run.getId(), c1.getId(), "rb-1", 1, UsageCategory.JUDGE, 25, 10, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO);

        recoveryService.recoverInterruptedRuns();

        EvalRunDetailView finished = awaitTerminalView(run.getId(), Duration.ofSeconds(10));
        assertThat(finished.budgetExceeded()).isTrue();
        assertThat(finished.budgetExceededReason()).isEqualTo(RunBudgetTracker.REASON_TOKENS);
        assertThat(finished.skippedCases()).isEqualTo(1);
        assertThat(finished.totalInputTokens()).isEqualTo(37L);
        assertThat(finished.totalOutputTokens()).isEqualTo(18L);
        assertThat(finished.judgeInputTokens()).isEqualTo(25L);
        assertThat(resultMapper.selectById(c2.getId()).getStatus()).isEqualTo(EvalResultStatus.SKIPPED.name());
    }

    @Test
    void recordsRetryAttemptsAndBlocksCostGateWhenPricingMissing() throws Exception {
        String token = loginAsAdmin();

        // 1. Retry accounting with mock-flaky
        long flakyProviderId = createMockProvider(token, "acct-flaky-" + System.nanoTime(), "mock-flaky",
                "{\"inputPer1k\":0.01,\"outputPer1k\":0.01}", 1.0);
        long dsRetry = createDataset(token, "acct-retry-ds-" + System.nanoTime());
        importVersion(token, dsRetry, List.of(
                caseWithContains("flaky-1", "Retry test question", "Retry ok", "Retry ok")));
        long flakyRunId = startAndAwaitRun(token, "acct-flaky-run", dsRetry, 1, flakyProviderId, true, false, null, 3);
        List<EvalUsageRecordEntity> flakyUsages = usageRecordMapper.selectList(
                new LambdaQueryWrapper<EvalUsageRecordEntity>().eq(EvalUsageRecordEntity::getRunId, flakyRunId));
        // Mock-flaky with failRate=1.0 fails attempts 1 & 2, succeeds on attempt 3 -> 3 TARGET usage rows persisted
        assertThat(flakyUsages).hasSize(3);

        // 2. OpenAI-compatible provider WITHOUT pricingJson -> UNKNOWN cost -> cost gate MUST BLOCK (Fail-Closed)
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""
                            {
                              "choices":[{"message":{"content":"Answer from upstream"}}],
                              "usage":{"prompt_tokens":100,"completion_tokens":50}
                            }
                            """));
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""
                            {
                              "choices":[{"message":{"content":"Answer from upstream"}}],
                              "usage":{"prompt_tokens":100,"completion_tokens":50}
                            }
                            """));
            server.start();
            String baseUrl = server.url("/v1").toString();

            long unpricedProviderId = createOpenAiProvider(
                    token, "acct-unpriced-" + System.nanoTime(), baseUrl, "test-key", "gpt-test", null);
            long pricedProviderId = createOpenAiProvider(
                    token, "acct-priced-" + System.nanoTime(), baseUrl, "test-key", "gpt-test",
                    "{\"inputPer1k\":0.001,\"outputPer1k\":0.002}");

            long dsLive = createDataset(token, "acct-live-ds-" + System.nanoTime());
            importVersion(token, dsLive, List.of(
                    caseWithContains("live-1", "Hi", "Answer from upstream", "Answer")));

            long costRuleId = createRunCostGateRule(token, "cost-gate-rule-" + System.nanoTime(), "0.50");

            // Unpriced run -> UNKNOWN -> BLOCKED
            long unpricedRunId = startAndAwaitRun(token, "unpriced-run", dsLive, 1, unpricedProviderId, true, false, null, 1);
            JsonNode unpricedRun = getJson(token, "/api/runs/" + unpricedRunId);
            assertThat(unpricedRun.path("costAccountingStatus").asText()).isEqualTo("UNKNOWN");
            assertThat(unpricedRun.path("totalInputTokens").asLong()).isEqualTo(100L);
            assertThat(unpricedRun.path("totalOutputTokens").asLong()).isEqualTo(50L);

            JsonNode unpricedGate = evaluateRunGate(token, costRuleId, unpricedRunId);
            assertThat(unpricedGate.path("status").asText()).isEqualTo("BLOCKED");
            assertThat(unpricedGate.path("triggers").get(0).path("message").asText()).contains("UNKNOWN");

            // Priced run -> REPORTED -> PASSED ($0.0002 <= $0.50)
            long pricedRunId = startAndAwaitRun(token, "priced-run", dsLive, 1, pricedProviderId, true, false, null, 1);
            JsonNode pricedRun = getJson(token, "/api/runs/" + pricedRunId);
            assertThat(pricedRun.path("costAccountingStatus").asText()).isEqualTo("REPORTED");
            assertThat(pricedRun.path("totalCostUsd").decimalValue()).isEqualByComparingTo("0.0002");

            JsonNode pricedGate = evaluateRunGate(token, costRuleId, pricedRunId);
            assertThat(pricedGate.path("status").asText()).isEqualTo("PASSED");
        }
    }

    @Test
    void embeddingClientReportsUsageAndDistinguishesPricedVsUnknownCost() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""
                            {
                              "data":[{"index":0,"embedding":[0.6,0.8]}],
                              "usage":{"prompt_tokens":200,"total_tokens":200}
                            }
                            """));
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""
                            {
                              "data":[{"index":0,"embedding":[0.6,0.8]}],
                              "usage":{"prompt_tokens":200,"total_tokens":200}
                            }
                            """));
            server.start();

            ProviderConfigEntity priced = new ProviderConfigEntity();
            priced.setBaseUrl(server.url("/v1").toString());
            priced.setDefaultModel("text-embedding-3-small");
            priced.setPricingJson("{\"inputPer1k\":0.001}");

            EmbeddingClient.EmbeddingBatchResult r1 = embeddingClient.embedBatchWithUsage(
                    priced, "k", "text-embedding-3-small", List.of("hello"), Duration.ofSeconds(5));
            assertThat(r1.inputTokens()).isEqualTo(200);
            assertThat(r1.costStatus()).isEqualTo(CostAccountingStatus.REPORTED);
            assertThat(r1.costUsd()).isEqualByComparingTo("0.0002");

            ProviderConfigEntity unpriced = new ProviderConfigEntity();
            unpriced.setBaseUrl(server.url("/v1").toString());
            unpriced.setDefaultModel("text-embedding-3-small");
            unpriced.setPricingJson(null);

            EmbeddingClient.EmbeddingBatchResult r2 = embeddingClient.embedBatchWithUsage(
                    unpriced, "k", "text-embedding-3-small", List.of("hello"), Duration.ofSeconds(5));
            assertThat(r2.inputTokens()).isEqualTo(200);
            assertThat(r2.costStatus()).isEqualTo(CostAccountingStatus.UNKNOWN);
            assertThat(r2.costUsd()).isNull();
        }
    }

    private EvalResultEntity seedResult(Long runId, String caseKey, EvalResultStatus status, int attemptCount) throws Exception {
        LocalDateTime now = LocalDateTime.now().minusMinutes(1);
        CaseSnapshot cs = new CaseSnapshot(caseKey, "d".repeat(64), "{\"question\":\"Q " + caseKey + "\"}", null, "Ans");
        EvalResultEntity r = new EvalResultEntity();
        r.setRunId(runId);
        r.setCaseKey(caseKey);
        r.setCaseHash(cs.caseHash());
        r.setCaseSnapshotJson(objectMapper.writeValueAsString(cs));
        r.setStatus(status.name());
        r.setScoreConclusion(EvalScoreConclusion.UNSCORED.name());
        r.setAttemptCount(attemptCount);
        r.setHasInterruptedUnknown(false);
        r.setInputTokens(0);
        r.setOutputTokens(0);
        r.setEstimatedCostUsd(BigDecimal.ZERO);
        r.setVersion(0);
        r.setCreatedAt(now);
        r.setUpdatedAt(now);
        if (status == EvalResultStatus.EXEC_SUCCEEDED) {
            r.setOutputText("Ans");
            r.setLatencyMs(5L);
            r.setFinishedAt(now);
        }
        resultMapper.insert(r);
        return r;
    }

    private void insertUsage(
            Long runId, Long resultId, String caseKey, int attemptNo, UsageCategory cat,
            int inTok, int outTok, BigDecimal cost, CostAccountingStatus status) {
        EvalUsageRecordEntity u = new EvalUsageRecordEntity();
        u.setRunId(runId);
        u.setEvalResultId(resultId);
        u.setCaseKey(caseKey);
        u.setAttemptNo(attemptNo);
        u.setCategory(cat.name());
        u.setProviderType("MOCK");
        u.setModelName("mock-good");
        u.setInputTokens(inTok);
        u.setOutputTokens(outTok);
        u.setCostUsd(cost);
        u.setCostStatus(status.name());
        u.setCreatedAt(LocalDateTime.now());
        usageRecordMapper.insert(u);
    }

    private EvalRunDetailView awaitTerminalView(Long runId, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            EvalRunDetailView d = evalRunService.getRunDetail(runId);
            if (EvalRunStatus.valueOf(d.status()).isTerminal()) {
                return d;
            }
            Thread.sleep(25);
        }
        return evalRunService.getRunDetail(runId);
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

    private long createMockProvider(String token, String name, String profile, String pricingJson, double failRate) throws Exception {
        String mockCfg = objectMapper.writeValueAsString(Map.of("profile", profile, "seed", 1, "latencyMs", 0, "failRate", failRate));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("providerType", "MOCK");
        body.put("defaultModel", profile);
        body.put("pricingJson", pricingJson);
        body.put("mockConfigJson", mockCfg);
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long createOpenAiProvider(
            String token, String name, String baseUrl, String apiKey, String model, String pricingJson) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("providerType", "OPENAI_COMPATIBLE");
        body.put("baseUrl", baseUrl);
        body.put("apiKey", apiKey);
        body.put("defaultModel", model);
        if (pricingJson != null) {
            body.put("pricingJson", pricingJson);
        }
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long createDataset(String token, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/datasets")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "usage accounting"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private void importVersion(String token, long datasetId, List<Map<String, Object>> cases) throws Exception {
        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "format", "JSON",
                                "content", objectMapper.writeValueAsString(cases),
                                "note", "v1"))))
                .andExpect(status().isOk());
    }

    private long startAndAwaitRun(
            String token, String name, long datasetId, int versionNo, long providerId,
            boolean ruleEval, boolean judgeEval, Long judgeProviderId, int maxAttempts) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("userPromptTemplate", "{{question}}");
        body.put("concurrency", 4);
        body.put("maxAttempts", maxAttempts);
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
        awaitTerminalView(runId, Duration.ofSeconds(15));
        return runId;
    }

    private long startAndAwaitRescore(
            String token, long sourceRunId, String name, boolean ruleEval, boolean judgeEval, Long judgeProviderId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval && judgeProviderId != null) {
            body.put("judgeProviderId", judgeProviderId);
            body.put("judgePassMinRawScore", 4);
        }
        MvcResult res = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminalView(runId, Duration.ofSeconds(15));
        return runId;
    }

    private long createRunCostGateRule(String token, String name, String maxUsd) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/gates/rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "scope", "RUN",
                                "enabled", true,
                                "conditions", List.of(Map.of(
                                        "metric", "TOTAL_COST_USD",
                                        "operator", "LTE",
                                        "threshold", new BigDecimal(maxUsd)))))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private JsonNode evaluateRunGate(String token, long ruleId, long runId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/gates/evaluate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ruleId", ruleId,
                                "scope", "RUN",
                                "targetId", runId))))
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
