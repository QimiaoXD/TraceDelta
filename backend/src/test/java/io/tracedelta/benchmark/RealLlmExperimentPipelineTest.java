package io.tracedelta.benchmark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.runner.EvalRunService;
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

/**
 * Zero-cost deterministic Mock verification of the controlled E5 experiment pipeline
 * (validates userPromptTemplate snapshot persistence, A/B scoring compatibility,
 * unified TARGET + JUDGE token/cost accounting, and L2 RESCORE KNOWN_ZERO vs Judge rescore).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RealLlmExperimentPipelineTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunService evalRunService;

    @Test
    void verifiesControlledE5PipelineEndToEndWithDeterministicMock() throws Exception {
        String token = RealLlmExperimentTest.loginAsAdmin(mockMvc, objectMapper);

        Map<String, Object> providerBody = new LinkedHashMap<>();
        providerBody.put("name", "e5-mock-pipeline-" + System.nanoTime());
        providerBody.put("providerType", "MOCK");
        providerBody.put("defaultModel", "mock-good");
        providerBody.put("pricingJson", "{\"inputPer1k\":0.00028,\"outputPer1k\":0.00042}");
        providerBody.put("mockConfigJson", "{\"profile\":\"mock-good\",\"seed\":7,\"latencyMs\":0}");

        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(providerBody)))
                .andExpect(status().isOk())
                .andReturn();
        long providerId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();

        String report = RealLlmExperimentTest.executeControlledPipeline(
                mockMvc,
                objectMapper,
                evalRunService,
                token,
                providerId,
                "mock-good",
                "mock://local",
                2,
                8,
                500.0,
                500,
                10_000L,
                "simulated mock pricing");

        assertThat(report).contains("A. Bare PROMPT（仅规则）");
        assertThat(report).contains("B. RAG HYBRID（仅规则）");
        assertThat(report).contains("C. RAG HYBRID（规则 + Judge）");
        assertThat(report).contains("`KNOWN_ZERO`");
        assertThat(report).contains("评分配置兼容性：`true`");
    }
}
