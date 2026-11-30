package io.tracedelta.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
class RagControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void bootstrapsBuiltinCorpusIdempotentlyAndSearchesAcrossAllThreeModes() throws Exception {
        String token = loginAsAdmin();

        // 1. Bootstrap built-in Chinese technical corpus + 20-case gold dataset
        MvcResult firstBoot = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.corpus.builtin").value(true))
                .andExpect(jsonPath("$.data.corpus.documentCount").value(24))
                .andExpect(jsonPath("$.data.datasetCaseCount").value(20))
                .andReturn();
        JsonNode boot1 = objectMapper.readTree(firstBoot.getResponse().getContentAsString()).path("data");
        long corpusId = boot1.path("corpus").path("id").asLong();
        long datasetId = boot1.path("datasetId").asLong();
        assertThat(boot1.path("corpus").path("chunkCount").asInt()).isGreaterThanOrEqualTo(24);

        // 2. Second bootstrap call is idempotent (same corpus & dataset)
        MvcResult secondBoot = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode boot2 = objectMapper.readTree(secondBoot.getResponse().getContentAsString()).path("data");
        assertThat(boot2.path("corpus").path("id").asLong()).isEqualTo(corpusId);
        assertThat(boot2.path("datasetId").asLong()).isEqualTo(datasetId);

        // 3. List chunks
        mockMvc.perform(get("/api/rag/corpora/" + corpusId + "/chunks")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].docId").value("doc-01"));

        // 4. Interactive search in BM25, VECTOR, and HYBRID modes
        for (String mode : List.of("BM25", "VECTOR", "HYBRID")) {
            MvcResult searchRes = mockMvc.perform(post("/api/rag/corpora/" + corpusId + "/search")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "query", "Java 21 虚拟线程为什么适合阻塞 IO 以及如何防止线程钉住 pinning",
                                    "mode", mode,
                                    "topK", 3,
                                    "hybridAlpha", 0.5))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.chunks.length()").value(3))
                    .andReturn();
            JsonNode chunks = objectMapper.readTree(searchRes.getResponse().getContentAsString())
                    .path("data").path("chunks");
            assertThat(chunks.get(0).path("docId").asText()).isEqualTo("doc-01");
        }

        // 5. Reindex with Mock embeddings
        mockMvc.perform(post("/api/rag/corpora/" + corpusId + "/reindex")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.chunkCount").isNumber());

        // 6. Custom corpus CRUD + delete
        MvcResult customRes = mockMvc.perform(post("/api/rag/corpora")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "custom-rag-" + System.nanoTime(),
                                "description", "custom test",
                                "chunkSize", 200,
                                "chunkOverlap", 30,
                                "documents", List.of(Map.of(
                                        "docId", "c-doc-1",
                                        "title", "测试文档",
                                        "content", "这是一个自定义中文 RAG 知识库测试文档内容。"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentCount").value(1))
                .andReturn();
        long customId = objectMapper.readTree(customRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        mockMvc.perform(delete("/api/rag/corpora/" + customId)
                        .header("Authorization", "Bearer " + token))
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
}
