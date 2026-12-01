package io.tracedelta.rag;

import io.tracedelta.common.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rag/corpora")
public class RagController {

    private final RagCorpusService corpusService;
    private final RagRetrievalService retrievalService;

    public RagController(RagCorpusService corpusService, RagRetrievalService retrievalService) {
        this.corpusService = corpusService;
        this.retrievalService = retrievalService;
    }

    @PostMapping("/bootstrap-builtin")
    public ApiResponse<BootstrapBuiltinRagView> bootstrapBuiltin() {
        return ApiResponse.ok(corpusService.bootstrapBuiltin());
    }

    @PostMapping
    public ApiResponse<RagCorpusView> create(@Valid @RequestBody CreateRagCorpusRequest request) {
        return ApiResponse.ok(corpusService.createCorpus(request));
    }

    @GetMapping
    public ApiResponse<List<RagCorpusView>> list() {
        return ApiResponse.ok(corpusService.listCorpora());
    }

    @GetMapping("/{id}")
    public ApiResponse<RagCorpusView> get(@PathVariable Long id) {
        return ApiResponse.ok(corpusService.getCorpus(id));
    }

    @GetMapping("/{id}/chunks")
    public ApiResponse<List<RagChunkView>> listChunks(@PathVariable Long id) {
        return ApiResponse.ok(corpusService.listChunks(id));
    }

    @PostMapping("/{id}/reindex")
    public ApiResponse<RagCorpusView> reindex(
            @PathVariable Long id,
            @RequestBody(required = false) ReindexRagCorpusRequest request) {
        return ApiResponse.ok(corpusService.reindexEmbeddings(id, request));
    }

    @PostMapping("/{id}/search")
    public ApiResponse<RagRetrievalResult> search(
            @PathVariable Long id,
            @Valid @RequestBody RagSearchRequest request) {
        return ApiResponse.ok(retrievalService.retrieve(
                id,
                request.query(),
                request.mode(),
                request.topK(),
                request.hybridAlpha(),
                request.embeddingProviderId(),
                request.embeddingModel(),
                request.expectedDocIds()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        corpusService.deleteCorpus(id);
        return ApiResponse.ok(null);
    }
}
