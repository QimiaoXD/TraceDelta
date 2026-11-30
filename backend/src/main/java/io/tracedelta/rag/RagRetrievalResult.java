package io.tracedelta.rag;

import java.util.List;

public record RagRetrievalResult(
        Long corpusId,
        String mode,
        int topK,
        double hybridAlpha,
        long latencyMs,
        List<RetrievedChunk> chunks,
        List<String> retrievedDocIds,
        List<String> expectedDocIds,
        List<String> missingDocIds,
        Boolean hitAtK,
        Double recallAtK,
        Double mrr) {
}
