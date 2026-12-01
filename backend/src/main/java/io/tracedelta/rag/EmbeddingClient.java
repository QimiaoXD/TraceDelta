package io.tracedelta.rag;

import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.runner.CostAccountingStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

public interface EmbeddingClient {

    record EmbeddingBatchResult(
            List<float[]> vectors,
            int inputTokens,
            BigDecimal costUsd,
            CostAccountingStatus costStatus) {}

    List<float[]> embedBatch(
            ProviderConfigEntity provider,
            String apiKeyPlain,
            String model,
            List<String> texts,
            Duration timeout);

    default EmbeddingBatchResult embedBatchWithUsage(
            ProviderConfigEntity provider,
            String apiKeyPlain,
            String model,
            List<String> texts,
            Duration timeout) {
        List<float[]> vectors = embedBatch(provider, apiKeyPlain, model, texts, timeout);
        return new EmbeddingBatchResult(vectors, 0, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO);
    }
}
