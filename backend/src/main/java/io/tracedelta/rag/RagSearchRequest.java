package io.tracedelta.rag;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record RagSearchRequest(
        @NotBlank(message = "query 不能为空") String query,
        RetrievalMode mode,
        Integer topK,
        Double hybridAlpha,
        Long embeddingProviderId,
        String embeddingModel,
        List<String> expectedDocIds) {
}
