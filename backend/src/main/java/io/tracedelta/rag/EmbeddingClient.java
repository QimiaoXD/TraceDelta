package io.tracedelta.rag;

import io.tracedelta.provider.ProviderConfigEntity;
import java.time.Duration;
import java.util.List;

public interface EmbeddingClient {

    List<float[]> embedBatch(
            ProviderConfigEntity provider,
            String apiKeyPlain,
            String model,
            List<String> texts,
            Duration timeout);
}
