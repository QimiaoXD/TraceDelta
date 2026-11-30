package io.tracedelta.rag;

public record RagRunMetricsView(
        Long runId,
        Long corpusId,
        String corpusName,
        String retrievalMode,
        Integer topK,
        Double hybridAlpha,
        int totalRetrievalSpans,
        int evaluatedCases,
        Double hitRateAtK,
        Double avgRecallAtK,
        Double mrr,
        Long avgRetrievalLatencyMs) {
}
