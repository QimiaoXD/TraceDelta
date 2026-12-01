package io.tracedelta.rag;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record CreateRagCorpusRequest(
        @NotBlank(message = "知识库名称不能为空") String name,
        String description,
        Integer chunkSize,
        Integer chunkOverlap,
        Long embeddingProviderId,
        String embeddingModel,
        @NotEmpty(message = "文档列表不能为空") List<DocumentInput> documents) {

    public record DocumentInput(
            @NotBlank(message = "docId 不能为空") String docId,
            @NotBlank(message = "title 不能为空") String title,
            @NotBlank(message = "content 不能为空") String content) {
    }
}
