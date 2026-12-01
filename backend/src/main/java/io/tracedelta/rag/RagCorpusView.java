package io.tracedelta.rag;

import java.time.LocalDateTime;

public record RagCorpusView(
        Long id,
        String name,
        String description,
        boolean builtin,
        int chunkSize,
        int chunkOverlap,
        Long embeddingProviderId,
        String embeddingModel,
        int documentCount,
        int chunkCount,
        LocalDateTime indexedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static RagCorpusView fromEntity(RagCorpusEntity e) {
        return new RagCorpusView(
                e.getId(),
                e.getName(),
                e.getDescription(),
                Boolean.TRUE.equals(e.getBuiltin()),
                e.getChunkSize() == null ? ChineseTextChunker.DEFAULT_CHUNK_SIZE : e.getChunkSize(),
                e.getChunkOverlap() == null ? ChineseTextChunker.DEFAULT_CHUNK_OVERLAP : e.getChunkOverlap(),
                e.getEmbeddingProviderId(),
                e.getEmbeddingModel(),
                e.getDocumentCount() == null ? 0 : e.getDocumentCount(),
                e.getChunkCount() == null ? 0 : e.getChunkCount(),
                e.getIndexedAt(),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }
}
