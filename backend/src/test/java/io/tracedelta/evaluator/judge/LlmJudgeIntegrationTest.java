package io.tracedelta.evaluator.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
class LlmJudgeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void runsRuleAndLlmJudgeTogetherWithUnifiedAndConclusionAndBreakdown() throws Exception {
        String token = loginAsAdmin();

        String jsonl = """
                {"case_key":"jg-01","input":{"question":"什么是Java21虚拟线程"},"reference_answer":"Java 21 虚拟线程是 JVM 调度的轻量级线程","assertions":[{"type":"contains","expected":"虚拟线程"}]}
                {"case_key":"jg-02","input":{"question":"什么是令牌桶限流"},"reference_answer":"令牌桶按固定速率补充令牌并允许突发流量","assertions":[{"type":"contains","expected":"令牌桶"}]}
                {"case_key":"jg-03","input":{"question":"什么是SSRF防护"},"reference_answer":"SSRF 防护用于拦截对回环和私网地址的访问","assertions":[{"type":"contains","expected":"SSRF"}]}
                """;
        long datasetId = createDatasetWithVersion(token, "judge-ds-" + System.nanoTime(), jsonl);
        long goodProvider = createMockProvider(token, "judge-good-" + System.nanoTime(), "mock-good", 11);
        long sloppyProvider = createMockProvider(token, "judge-sloppy-" + System.nanoTime(), "mock-sloppy", 7);

        // 1. Good target + Mock Judge -> rule + llm_judge both pass
        long goodRunId = startAndAwaitJudgeRun(token, "judge-good-run", datasetId, goodProvider, goodProvider, true, 4);
        MvcResult goodDetailRes = mockMvc.perform(get("/api/runs/" + goodRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.llmJudgeEnabled").value(true))
                .andExpect(jsonPath("$.data.passedCases").value(3))
                .andReturn();
        JsonNode goodDetail = objectMapper.readTree(goodDetailRes.getResponse().getContentAsString()).path("data");
        assertThat(goodDetail.path("passRate").decimalValue()).isEqualByComparingTo("1.0000");

        // Breakdown includes both 'contains' and 'llm_judge'
        MvcResult breakdownRes = mockMvc.perform(get("/api/runs/" + goodRunId + "/score-breakdown")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode breakdown = objectMapper.readTree(breakdownRes.getResponse().getContentAsString()).path("data");
        assertThat(breakdown.size()).isEqualTo(2);

        // Inspect scores of first case
        MvcResult resultsRes = mockMvc.perform(get("/api/runs/" + goodRunId + "/results")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstResult = objectMapper.readTree(resultsRes.getResponse().getContentAsString())
                .path("data").get(0);
        long firstResultId = firstResult.path("id").asLong();
        assertThat(firstResult.path("assertionTotal").asInt()).isEqualTo(2);
        assertThat(firstResult.path("assertionPassed").asInt()).isEqualTo(2);

        mockMvc.perform(get("/api/runs/" + goodRunId + "/results/" + firstResultId + "/scores")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        // 2. Judge-only run (ruleEvalEnabled=false, llmJudgeEnabled=true) against sloppy target
        // Must still score all cases via llm_judge, never mark EXEC_FAILED
        long judgeOnlyRunId = startAndAwaitJudgeRun(
                token, "judge-only-sloppy", datasetId, sloppyProvider, goodProvider, false, 4);
        MvcResult judgeOnlyRes = mockMvc.perform(get("/api/runs/" + judgeOnlyRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.scoredCases").value(3))
                .andExpect(jsonPath("$.data.failedCases").value(0))
                .andReturn();
        JsonNode judgeOnly = objectMapper.readTree(judgeOnlyRes.getResponse().getContentAsString()).path("data");
        assertThat(judgeOnly.path("llmJudgeEnabled").asBoolean()).isTrue();
        assertThat(judgeOnly.path("ruleEvalEnabled").asBoolean()).isFalse();

        // Cleanup
        mockMvc.perform(delete("/api/runs/" + goodRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + judgeOnlyRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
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
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "judge test"))))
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

    private long startAndAwaitJudgeRun(
            String token,
            String name,
            long datasetId,
            long providerId,
            long judgeProviderId,
            boolean ruleEvalEnabled,
            int minRawScore) throws Exception {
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
        body.put("llmJudgeEnabled", true);
        body.put("judgeProviderId", judgeProviderId);
        body.put("judgePassMinRawScore", minRawScore);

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
}
