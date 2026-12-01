package io.tracedelta.rag;

import io.tracedelta.runner.CostAccountingStatus;
import java.math.BigDecimal;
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
        Double mrr,
        int embeddingInputTokens,
        BigDecimal embeddingCostUsd,
        CostAccountingStatus embeddingCostStatus,
        String embeddingProviderType,
        String embeddingModel) {

    public RagRetrievalResult(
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
        this(
                corpusId, mode, topK, hybridAlpha, latencyMs,
                chunks, retrievedDocIds, expectedDocIds, missingDocIds, hitAtK, recallAtK, mrr,
                0, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO, null, null);
    }
}
