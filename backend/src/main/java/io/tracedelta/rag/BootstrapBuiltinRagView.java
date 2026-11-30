package io.tracedelta.rag;

public record BootstrapBuiltinRagView(
        RagCorpusView corpus,
        Long datasetId,
        String datasetName,
        int datasetVersionNo,
        int datasetCaseCount) {
}
