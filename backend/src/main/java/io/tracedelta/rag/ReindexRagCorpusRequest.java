package io.tracedelta.rag;

public record ReindexRagCorpusRequest(
        Long embeddingProviderId,
        String embeddingModel) {
}
