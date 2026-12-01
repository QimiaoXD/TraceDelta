package io.tracedelta.rag;

import java.time.LocalDateTime;

public record RagChunkView(
        Long id,
        Long corpusId,
        String docId,
        String chunkKey,
        String title,
        String content,
        int charCount,
        Integer embeddingDim,
        LocalDateTime createdAt) {

    public static RagChunkView fromEntity(RagChunkEntity e) {
        return new RagChunkView(
                e.getId(),
                e.getCorpusId(),
                e.getDocId(),
                e.getChunkKey(),
                e.getTitle(),
                e.getContent(),
                e.getCharCount() == null ? 0 : e.getCharCount(),
                e.getEmbeddingDim(),
                e.getCreatedAt());
    }
}
