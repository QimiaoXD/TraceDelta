package io.tracedelta.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.provider.ProviderConfigEntity;
import java.time.Duration;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleEmbeddingClientTest {

    private MockWebServer server;
    private OpenAiCompatibleEmbeddingClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        client = new OpenAiCompatibleEmbeddingClient(new ObjectMapper());
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void callsEmbeddingsEndpointAndParsesVectorsInIndexOrder() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""
                        {
                          "data": [
                            {"index": 1, "embedding": [0.0, 1.0, 0.0]},
                            {"index": 0, "embedding": [1.0, 0.0, 0.0]}
                          ]
                        }
                        """));

        ProviderConfigEntity provider = new ProviderConfigEntity();
        provider.setName("test-emb");
        provider.setBaseUrl(server.url("/v1").toString());
        provider.setDefaultModel("text-embedding-3-small");

        List<float[]> vectors = client.embedBatch(
                provider, "sk-test-emb-key", "bge-m3", List.of("第一段", "第二段"), Duration.ofSeconds(5));

        RecordedRequest req = server.takeRequest();
        assertThat(req.getPath()).isEqualTo("/v1/embeddings");
        assertThat(req.getHeader("Authorization")).isEqualTo("Bearer sk-test-emb-key");
        assertThat(req.getBody().readUtf8()).contains("bge-m3");

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).containsExactly(1.0f, 0.0f, 0.0f);
        assertThat(vectors.get(1)).containsExactly(0.0f, 1.0f, 0.0f);
    }

    @Test
    void throwsBizExceptionOnUpstreamErrorStatus() {
        server.enqueue(new MockResponse().setResponseCode(429).setBody("{\"error\":\"rate limited\"}"));
        ProviderConfigEntity provider = new ProviderConfigEntity();
        provider.setName("test-emb");
        provider.setBaseUrl(server.url("/v1").toString());

        assertThatThrownBy(() -> client.embedBatch(
                provider, "sk-test", "bge-m3", List.of("hello"), Duration.ofSeconds(5)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("429");
    }
}
