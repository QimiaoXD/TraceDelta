package io.tracedelta.rag;

public record RetrievedChunk(
        Long chunkId,
        String docId,
        String chunkKey,
        String title,
        String content,
        int rank,
        double score,
        Double bm25Score,
        Double vectorScore) {
}
