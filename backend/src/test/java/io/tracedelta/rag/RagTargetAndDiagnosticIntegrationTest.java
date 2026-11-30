package io.tracedelta.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
class RagTargetAndDiagnosticIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void executesRagRunRecordsRetrievalSpansMetricsAndEmitsMissingDocDiagnosticInDiff() throws Exception {
        String token = loginAsAdmin();

        // 1. Bootstrap built-in 24-doc Chinese corpus + 20-case gold dataset
        MvcResult bootRes = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode boot = objectMapper.readTree(bootRes.getResponse().getContentAsString()).path("data");
        long fullCorpusId = boot.path("corpus").path("id").asLong();
        long goldDatasetId = boot.path("datasetId").asLong();

        long mockProviderId = createMockProvider(token, "rag-mock-good-" + System.nanoTime());

        // 2. Execute full RAG run (HYBRID, topK=3) on built-in corpus & dataset
        long baseRunId = startAndAwaitRagRun(
                token, "rag-hybrid-full", goldDatasetId, 1, mockProviderId, fullCorpusId, "HYBRID", 3, 0.5);

        mockMvc.perform(get("/api/runs/" + baseRunId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.targetType").value("RAG"))
                .andExpect(jsonPath("$.data.ragCorpusId").value(fullCorpusId));

        // Verify GET /api/runs/{id}/rag-metrics
        MvcResult metricsRes = mockMvc.perform(get("/api/runs/" + baseRunId + "/rag-metrics")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.retrievalMode").value("HYBRID"))
                .andExpect(jsonPath("$.data.evaluatedCases").value(20))
                .andReturn();
        JsonNode metrics = objectMapper.readTree(metricsRes.getResponse().getContentAsString()).path("data");
        assertThat(metrics.path("hitRateAtK").asDouble()).isGreaterThan(0.8);
        assertThat(metrics.path("avgRecallAtK").asDouble()).isGreaterThan(0.8);
        assertThat(metrics.path("mrr").asDouble()).isGreaterThan(0.7);

        // Verify Trace contains RETRIEVAL span with retrieved_doc_ids
        MvcResult resultsRes = mockMvc.perform(get("/api/runs/" + baseRunId + "/results")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = objectMapper.readTree(resultsRes.getResponse().getContentAsString())
                .path("data").get(0).path("traceId").asText();
        MvcResult traceRes = mockMvc.perform(get("/api/traces/" + traceId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode spans = objectMapper.readTree(traceRes.getResponse().getContentAsString()).path("data").path("spans");
        boolean hasRetrievalSpan = false;
        for (JsonNode s : spans) {
            if ("RETRIEVAL".equals(s.path("spanKind").asText())) {
                hasRetrievalSpan = true;
                assertThat(s.path("attributesJson").asText()).contains("tracedelta.rag.retrieved_doc_ids");
            }
        }
        assertThat(hasRetrievalSpan).isTrue();

        // 3. Create a degraded corpus missing doc-01..doc-20 to verify honest Mock refusal + RAG_MISSING_EXPECTED_DOC diagnosis
        MvcResult degradedCorpusRes = mockMvc.perform(post("/api/rag/corpora")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "degraded-rag-corpus-" + System.nanoTime(),
                                "description", "missing expected docs",
                                "documents", List.of(Map.of(
                                        "docId", "doc-unrelated-99",
                                        "title", "天气预报示例",
                                        "content", "今天晴转多云，微风，最高气温二十五摄氏度。"))))))
                .andExpect(status().isOk())
                .andReturn();
        long degradedCorpusId = objectMapper.readTree(degradedCorpusRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        long candRunId = startAndAwaitRagRun(
                token, "rag-degraded-missing", goldDatasetId, 1, mockProviderId, degradedCorpusId, "BM25", 1, 0.5);

        // Honest Mock RAG must NOT pass when retrieval misses expected_doc_ids
        MvcResult candDetailRes = mockMvc.perform(get("/api/runs/" + candRunId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andReturn();
        JsonNode candDetail = objectMapper.readTree(candDetailRes.getResponse().getContentAsString()).path("data");
        assertThat(candDetail.path("passedCases").asInt()).isEqualTo(0);

        // Diff between full corpus run and degraded corpus run must emit RAG_MISSING_EXPECTED_DOC with primaryStep=RETRIEVAL
        MvcResult diffRes = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "RAG full vs degraded",
                                "baseRunId", baseRunId,
                                "candidateRunId", candRunId))))
                .andExpect(status().isOk())
                .andReturn();
        long diffId = objectMapper.readTree(diffRes.getResponse().getContentAsString()).path("data").path("id").asLong();

        MvcResult diffCasesRes = mockMvc.perform(get("/api/diffs/" + diffId + "/cases")
                        .param("onlyRegressed", "true")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode regCases = objectMapper.readTree(diffCasesRes.getResponse().getContentAsString()).path("data");
        assertThat(regCases.size()).isGreaterThan(0);

        boolean foundMissingDocClue = false;
        for (JsonNode c : regCases) {
            if ("rag-01".equals(c.path("caseKey").asText())) {
                JsonNode diag = c.path("diagnostics");
                assertThat(diag.path("primaryStep").asText()).isEqualTo("RETRIEVAL");
                for (JsonNode clue : diag.path("clues")) {
                    if ("RAG_MISSING_EXPECTED_DOC".equals(clue.path("code").asText())) {
                        foundMissingDocClue = true;
                        assertThat(clue.path("severity").asText()).isEqualTo("HIGH");
                        assertThat(clue.path("summary").asText()).contains("doc-01");
                    }
                }
            }
        }
        assertThat(foundMissingDocClue).isTrue();

        // Cleanup
        mockMvc.perform(delete("/api/diffs/" + diffId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + candRunId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/runs/" + baseRunId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/rag/corpora/" + degradedCorpusId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
    }

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private long createMockProvider(String token, String name) throws Exception {
        String mockCfg = objectMapper.writeValueAsString(Map.of("profile", "mock-good", "seed", 1, "latencyMs", 0));
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "providerType", "MOCK",
                                "defaultModel", "mock-good",
                                "mockConfigJson", mockCfg))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long startAndAwaitRagRun(
            String token,
            String name,
            long datasetId,
            int versionNo,
            long providerId,
            long corpusId,
            String mode,
            int topK,
            double alpha) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "RAG");
        body.put("providerId", providerId);
        body.put("ragCorpusId", corpusId);
        body.put("ragRetrievalMode", mode);
        body.put("ragTopK", topK);
        body.put("ragHybridAlpha", alpha);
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
            MvcResult poll = mockMvc.perform(get("/api/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            String st = objectMapper.readTree(poll.getResponse().getContentAsString()).path("data").path("status").asText();
            if ("COMPLETED".equals(st) || "PARTIAL_FAILED".equals(st) || "FAILED".equals(st)) {
                return runId;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("RAG run did not complete in time: " + runId);
    }
}
