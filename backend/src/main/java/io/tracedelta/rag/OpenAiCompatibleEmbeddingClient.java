package io.tracedelta.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.provider.ProviderConfigEntity;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleEmbeddingClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public List<float[]> embedBatch(
            ProviderConfigEntity provider,
            String apiKeyPlain,
            String model,
            List<String> texts,
            Duration timeout) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        String url = normalizeBaseUrl(provider.getBaseUrl()) + "/embeddings";
        String effectiveModel = (model == null || model.isBlank()) ? provider.getDefaultModel() : model.trim();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", effectiveModel);
        payload.put("input", texts);

        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(timeout == null ? Duration.ofSeconds(30) : timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            if (apiKeyPlain != null && !apiKeyPlain.isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + apiKeyPlain);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new BizException(
                        ErrorCode.PROVIDER_ERROR,
                        "Embedding 接口返回异常状态码 " + resp.statusCode() + ": " + trim(resp.body()));
            }
            return parseVectors(resp.body(), texts.size());
        } catch (BizException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BizException(ErrorCode.PROVIDER_ERROR, "Embedding 接口调用失败: " + ex.getMessage());
        }
    }

    private List<float[]> parseVectors(String rawBody, int expectedSize) throws Exception {
        JsonNode root = objectMapper.readTree(rawBody);
        JsonNode data = root.path("data");
        if (!data.isArray() || data.size() != expectedSize) {
            throw new BizException(ErrorCode.PROVIDER_ERROR, "Embedding 响应 data 数量不匹配");
        }
        record IndexedVec(int index, float[] vec) {}
        List<IndexedVec> parsed = new ArrayList<>(expectedSize);
        for (int i = 0; i < data.size(); i++) {
            JsonNode item = data.get(i);
            int idx = item.hasNonNull("index") ? item.get("index").asInt() : i;
            JsonNode embNode = item.path("embedding");
            if (!embNode.isArray() || embNode.isEmpty()) {
                throw new BizException(ErrorCode.PROVIDER_ERROR, "Embedding 响应缺少向量数组");
            }
            float[] vec = new float[embNode.size()];
            for (int j = 0; j < embNode.size(); j++) {
                vec[j] = (float) embNode.get(j).asDouble();
            }
            parsed.add(new IndexedVec(idx, vec));
        }
        parsed.sort(Comparator.comparingInt(IndexedVec::index));
        return parsed.stream().map(IndexedVec::vec).toList();
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "Embedding 渠道缺少 baseUrl");
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String trim(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }
}
