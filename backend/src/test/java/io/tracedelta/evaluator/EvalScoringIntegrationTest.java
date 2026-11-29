package io.tracedelta.evaluator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.trace.SpanKind;
import io.tracedelta.trace.TraceSpanEntity;
import io.tracedelta.trace.TraceSpanMapper;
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
class EvalScoringIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalScoreMapper evalScoreMapper;

    @Autowired
    private TraceSpanMapper traceSpanMapper;

    @Test
    void scoresMockGoodAndMockSloppyWithAndPassQualityScoreBreakdownAndEvaluatorSpan() throws Exception {
        String token = loginAsAdmin();
        StringBuilder jsonl = new StringBuilder();
        for (int i = 1; i <= 10; i++) {
            jsonl.append(String.format(
                    "{\"case_key\":\"sc-%02d\",\"input\":{\"question\":\"Q%d\"},\"reference_answer\":\"{\\\"answer\\\":\\\"ok-%d\\\"}\","
                            + "\"assertions\":[{\"type\":\"json_valid\"},{\"type\":\"contains\",\"expected\":\"ok-%d\"}]}\n",
                    i, i, i, i));
        }
        long datasetId = createDataset(token, "scoring-good-sloppy-ds", jsonl.toString());
        long goodProviderId = createMockProvider(token, "scoring-mock-good", "mock-good", 7);
        long sloppyProviderId = createMockProvider(token, "scoring-mock-sloppy", "mock-sloppy", 7);

        long goodRunId = startRun(token, "run-good", datasetId, goodProviderId, true);
        JsonNode goodDetail = pollUntilTerminal(token, goodRunId);
        assertThat(goodDetail.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(goodDetail.path("ruleEvalEnabled").asBoolean()).isTrue();
        assertThat(goodDetail.path("scoredCases").asInt()).isEqualTo(10);
        assertThat(goodDetail.path("passedCases").asInt()).isEqualTo(10);
        assertThat(goodDetail.path("scoreFailedCases").asInt()).isEqualTo(0);
        assertThat(goodDetail.path("passRate").decimalValue()).isEqualByComparingTo("1.0000");
        assertThat(goodDetail.path("avgQualityScore").decimalValue()).isEqualByComparingTo("1.0000");

        // Breakdown API distinguishes evaluator types
        MvcResult breakdownRes = mockMvc.perform(get("/api/runs/" + goodRunId + "/score-breakdown")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode breakdownData = objectMapper.readTree(breakdownRes.getResponse().getContentAsString()).path("data");
        assertThat(breakdownData).hasSize(2);

        // Verify EVALUATOR span was emitted under CASE_ROOT
        JsonNode goodResults = listResults(token, goodRunId, null);
        String firstTraceId = goodResults.get(0).path("traceId").asText();
        List<TraceSpanEntity> spans = traceSpanMapper.findByTraceIdOrdered(firstTraceId);
        assertThat(spans).anyMatch(s -> SpanKind.EVALUATOR.name().equals(s.getSpanKind()));

        // Sloppy run: broken JSON fails assertions, yet Run status MUST remain COMPLETED (not PARTIAL_FAILED)
        long sloppyRunId = startRun(token, "run-sloppy", datasetId, sloppyProviderId, true);
        JsonNode sloppyDetail = pollUntilTerminal(token, sloppyRunId);
        assertThat(sloppyDetail.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(sloppyDetail.path("succeededCases").asInt()).isEqualTo(10);
        assertThat(sloppyDetail.path("failedCases").asInt()).isEqualTo(0);
        assertThat(sloppyDetail.path("scoreFailedCases").asInt()).isGreaterThan(0);
        assertThat(sloppyDetail.path("passRate").decimalValue()).isLessThan(java.math.BigDecimal.ONE);

        JsonNode failedOnly = listResults(token, sloppyRunId, "FAILED");
        assertThat(failedOnly.size()).isEqualTo(sloppyDetail.path("scoreFailedCases").asInt());
        long failedResultId = failedOnly.get(0).path("id").asLong();
        assertThat(failedOnly.get(0).path("status").asText()).isEqualTo("EXEC_SUCCEEDED");
        assertThat(failedOnly.get(0).path("scoreConclusion").asText()).isEqualTo("FAILED");

        MvcResult scoresRes = mockMvc.perform(get("/api/runs/" + sloppyRunId + "/results/" + failedResultId + "/scores")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode scoresData = objectMapper.readTree(scoresRes.getResponse().getContentAsString()).path("data");
        assertThat(scoresData).hasSize(2);
        assertThat(scoresData.get(0).path("evaluatorType").asText()).isEqualTo("json_valid");
        assertThat(scoresData.get(0).path("passed").asBoolean()).isFalse();

        // Cascade delete cleans eval_score rows
        assertThat(evalScoreMapper.findByRunIdOrdered(sloppyRunId)).isNotEmpty();
        mockMvc.perform(delete("/api/runs/" + sloppyRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(evalScoreMapper.findByRunIdOrdered(sloppyRunId)).isEmpty();
    }

    @Test
    void separatesPartialPassQualityScoreFromAndPassAndHandlesUnknownEvaluatorFailClosed() throws Exception {
        String token = loginAsAdmin();
        String jsonl = """
                {"case_key":"partial-1","input":{"question":"Q1"},"reference_answer":"{\\"answer\\":\\"alpha\\"}","assertions":[{"type":"json_valid"},{"type":"contains","expected":"beta"}]}
                {"case_key":"unknown-1","input":{"question":"Q2"},"reference_answer":"ok","assertions":[{"type":"tool_call","expected":"search"}]}
                """;
        long datasetId = createDataset(token, "scoring-partial-unknown-ds", jsonl);
        long providerId = createMockProvider(token, "scoring-mock-partial", "mock-good", 1);

        long runId = startRun(token, "run-partial-unknown", datasetId, providerId, true);
        JsonNode detail = pollUntilTerminal(token, runId);
        assertThat(detail.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(detail.path("passedCases").asInt()).isEqualTo(0);
        assertThat(detail.path("scoreFailedCases").asInt()).isEqualTo(2);
        assertThat(detail.path("passRate").decimalValue()).isEqualByComparingTo("0.0000");
        assertThat(detail.path("avgQualityScore").decimalValue()).isEqualByComparingTo("0.2500");

        JsonNode results = listResults(token, runId, null);
        JsonNode partial = results.get(0);
        assertThat(partial.path("scoreConclusion").asText()).isEqualTo("FAILED");
        assertThat(partial.path("qualityScore").decimalValue()).isEqualByComparingTo("0.5000");
        assertThat(partial.path("assertionTotal").asInt()).isEqualTo(2);
        assertThat(partial.path("assertionPassed").asInt()).isEqualTo(1);

        JsonNode unknown = results.get(1);
        assertThat(unknown.path("status").asText()).isEqualTo("EXEC_SUCCEEDED");
        assertThat(unknown.path("scoreConclusion").asText()).isEqualTo("FAILED");
        assertThat(unknown.path("qualityScore").decimalValue()).isEqualByComparingTo("0.0000");

        MvcResult scoresRes = mockMvc.perform(get("/api/runs/" + runId + "/results/" + unknown.path("id").asLong() + "/scores")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode unknownScores = objectMapper.readTree(scoresRes.getResponse().getContentAsString()).path("data");
        assertThat(unknownScores).hasSize(1);
        assertThat(unknownScores.get(0).path("reason").asText()).contains("Unsupported evaluator type");
    }

    @Test
    void leavesCasesUnscoredWithNullPassRateWhenRuleEvalDisabledOrNoAssertions() throws Exception {
        String token = loginAsAdmin();
        String jsonlWithAssertions = """
                {"case_key":"u1","input":{"question":"Q1"},"reference_answer":"ok","assertions":[{"type":"contains","expected":"ok"}]}
                """;
        long datasetId = createDataset(token, "scoring-disabled-ds", jsonlWithAssertions);
        long providerId = createMockProvider(token, "scoring-mock-disabled", "mock-good", 2);

        long disabledRunId = startRun(token, "run-disabled", datasetId, providerId, false);
        JsonNode detail = pollUntilTerminal(token, disabledRunId);
        assertThat(detail.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(detail.path("ruleEvalEnabled").asBoolean()).isFalse();
        assertThat(detail.path("scoredCases").asInt()).isEqualTo(0);
        assertThat(detail.path("unscoredCases").asInt()).isEqualTo(1);
        assertThat(detail.path("passRate").isNull()).isTrue();
        assertThat(detail.path("avgQualityScore").isNull()).isTrue();

        JsonNode results = listResults(token, disabledRunId, "UNSCORED");
        assertThat(results).hasSize(1);
        assertThat(results.get(0).path("qualityScore").isNull()).isTrue();
    }

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("token").asText();
    }

    private long createDataset(String token, String name, String jsonl) throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/datasets")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "description", "scoring test"))))
                .andExpect(status().isOk())
                .andReturn();
        long datasetId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(post("/api/datasets/" + datasetId + "/versions/import")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("format", "JSONL", "content", jsonl, "note", "v1"))))
                .andExpect(status().isOk());
        return datasetId;
    }

    private long createMockProvider(String token, String name, String profile, long seed) throws Exception {
        String mockCfg = String.format("{\"profile\":\"%s\",\"seed\":%d,\"latencyMs\":0}", profile, seed);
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
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("id").asLong();
    }

    private long startRun(String token, String name, long datasetId, long providerId, boolean ruleEvalEnabled) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", 1);
        body.put("providerId", providerId);
        body.put("concurrency", 4);
        body.put("maxAttempts", 2);
        body.put("ruleEvalEnabled", ruleEvalEnabled);
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private JsonNode pollUntilTerminal(String token, long runId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult res = mockMvc.perform(get("/api/runs/" + runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
            String status = data.path("status").asText();
            if (!"PENDING".equals(status) && !"RUNNING".equals(status)) {
                return data;
            }
            Thread.sleep(30L);
        }
        throw new AssertionError("Run did not reach terminal state in time: " + runId);
    }

    private JsonNode listResults(String token, long runId, String scoreConclusion) throws Exception {
        var req = get("/api/runs/" + runId + "/results").header("Authorization", "Bearer " + token);
        if (scoreConclusion != null) {
            req.param("scoreConclusion", scoreConclusion);
        }
        MvcResult res = mockMvc.perform(req).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
