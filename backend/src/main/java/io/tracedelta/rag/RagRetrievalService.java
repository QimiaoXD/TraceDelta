package io.tracedelta.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.provider.ProviderService;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.runner.CostAccountingStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class RagRetrievalService {

    public static final int DEFAULT_TOP_K = 3;
    public static final double DEFAULT_HYBRID_ALPHA = 0.5;

    private final RagCorpusMapper corpusMapper;
    private final RagChunkMapper chunkMapper;
    private final Bm25Retriever bm25Retriever;
    private final VectorRetriever vectorRetriever;
    private final HybridRetriever hybridRetriever;
    private final MockEmbeddingClient mockEmbeddingClient;
    private final OpenAiCompatibleEmbeddingClient openAiEmbeddingClient;
    private final ProviderService providerService;
    private final ObjectMapper objectMapper;

    public RagRetrievalService(
            RagCorpusMapper corpusMapper,
            RagChunkMapper chunkMapper,
            Bm25Retriever bm25Retriever,
            VectorRetriever vectorRetriever,
            HybridRetriever hybridRetriever,
            MockEmbeddingClient mockEmbeddingClient,
            OpenAiCompatibleEmbeddingClient openAiEmbeddingClient,
            ProviderService providerService,
            ObjectMapper objectMapper) {
        this.corpusMapper = corpusMapper;
        this.chunkMapper = chunkMapper;
        this.bm25Retriever = bm25Retriever;
        this.vectorRetriever = vectorRetriever;
        this.hybridRetriever = hybridRetriever;
        this.mockEmbeddingClient = mockEmbeddingClient;
        this.openAiEmbeddingClient = openAiEmbeddingClient;
        this.providerService = providerService;
        this.objectMapper = objectMapper;
    }

    public record IrMetrics(
            boolean hitAtK,
            double recallAtK,
            double mrr,
            List<String> missingDocIds) {
    }

    public RagRetrievalResult retrieve(
            Long corpusId,
            String query,
            RetrievalMode mode,
            Integer topK,
            Double hybridAlpha,
            Long embeddingProviderId,
            String embeddingModel,
            List<String> expectedDocIds) {
        long startNanos = System.nanoTime();
        RagCorpusEntity corpus = corpusMapper.selectById(corpusId);
        if (corpus == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "RAG 知识库不存在: " + corpusId);
        }
        RetrievalMode effectiveMode = mode == null ? RetrievalMode.HYBRID : mode;
        int effectiveTopK = topK == null ? DEFAULT_TOP_K : Math.max(1, Math.min(20, topK));
        double effectiveAlpha = hybridAlpha == null ? DEFAULT_HYBRID_ALPHA : Math.max(0.0, Math.min(1.0, hybridAlpha));

        List<RagChunkEntity> chunks = chunkMapper.findByCorpusIdOrdered(corpusId);
        if (chunks.isEmpty()) {
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000L;
            List<String> cleanExpected = cleanDocIds(expectedDocIds);
            IrMetrics ir = cleanExpected.isEmpty() ? null : computeIrMetrics(List.of(), cleanExpected);
            return new RagRetrievalResult(
                    corpusId, effectiveMode.name(), effectiveTopK, effectiveAlpha, elapsed,
                    List.of(), List.of(), cleanExpected,
                    ir == null ? List.of() : ir.missingDocIds(),
                    ir == null ? null : ir.hitAtK(),
                    ir == null ? null : ir.recallAtK(),
                    ir == null ? null : ir.mrr());
        }

        Map<Long, Double> bm25Scores = (effectiveMode == RetrievalMode.BM25 || effectiveMode == RetrievalMode.HYBRID)
                ? bm25Retriever.scoreAll(query, chunks)
                : Map.of();

        Map<Long, Double> vectorScores = Map.of();
        int embInputTokens = 0;
        BigDecimal embCostUsd = BigDecimal.ZERO;
        CostAccountingStatus embCostStatus = CostAccountingStatus.KNOWN_ZERO;
        String embProviderType = null;
        String embModelUsed = null;
        if (effectiveMode == RetrievalMode.VECTOR || effectiveMode == RetrievalMode.HYBRID) {
            Long effEmbProviderId = embeddingProviderId != null ? embeddingProviderId : corpus.getEmbeddingProviderId();
            String effEmbModel = (embeddingModel != null && !embeddingModel.isBlank())
                    ? embeddingModel
                    : corpus.getEmbeddingModel();
            QueryEmbedOutcome embedded = embedQueryWithUsage(query, effEmbProviderId, effEmbModel);
            embInputTokens = embedded.inputTokens();
            embCostUsd = embedded.costUsd();
            embCostStatus = embedded.costStatus();
            embProviderType = embedded.providerType();
            embModelUsed = embedded.modelName();
            Map<Long, float[]> chunkVecs = parseChunkVectors(chunks, embedded.vector().length);
            vectorScores = vectorRetriever.scoreAll(embedded.vector(), chunks, chunkVecs);
        }

        Map<Long, Double> finalScores = switch (effectiveMode) {
            case BM25 -> bm25Scores;
            case VECTOR -> vectorScores;
            case HYBRID -> hybridRetriever.fuse(bm25Scores, vectorScores, effectiveAlpha);
        };

        List<RagChunkEntity> ranked = new ArrayList<>(chunks);
        ranked.sort(Comparator
                .comparingDouble((RagChunkEntity c) -> finalScores.getOrDefault(c.getId(), 0.0))
                .reversed()
                .thenComparingLong(RagChunkEntity::getId));

        int limit = Math.min(effectiveTopK, ranked.size());
        List<RetrievedChunk> topChunks = new ArrayList<>(limit);
        Set<String> uniqueRetrievedDocs = new LinkedHashSet<>();
        for (int i = 0; i < limit; i++) {
            RagChunkEntity c = ranked.get(i);
            uniqueRetrievedDocs.add(c.getDocId());
            topChunks.add(new RetrievedChunk(
                    c.getId(),
                    c.getDocId(),
                    c.getChunkKey(),
                    c.getTitle(),
                    c.getContent(),
                    i + 1,
                    round4(finalScores.getOrDefault(c.getId(), 0.0)),
                    bm25Scores.containsKey(c.getId()) ? round4(bm25Scores.get(c.getId())) : null,
                    vectorScores.containsKey(c.getId()) ? round4(vectorScores.get(c.getId())) : null));
        }

        List<String> retrievedDocList = new ArrayList<>(uniqueRetrievedDocs);
        List<String> cleanExpected = cleanDocIds(expectedDocIds);
        IrMetrics ir = cleanExpected.isEmpty() ? null : computeIrMetrics(retrievedDocList, cleanExpected);
        long elapsed = (System.nanoTime() - startNanos) / 1_000_000L;

        return new RagRetrievalResult(
                corpusId,
                effectiveMode.name(),
                effectiveTopK,
                effectiveAlpha,
                elapsed,
                topChunks,
                retrievedDocList,
                cleanExpected,
                ir == null ? List.of() : ir.missingDocIds(),
                ir == null ? null : ir.hitAtK(),
                ir == null ? null : ir.recallAtK(),
                ir == null ? null : ir.mrr(),
                embInputTokens,
                embCostUsd,
                embCostStatus,
                embProviderType,
                embModelUsed);
    }

    public static IrMetrics computeIrMetrics(List<String> retrievedDocIdsOrdered, List<String> expectedDocIds) {
        List<String> cleanExpected = cleanDocIds(expectedDocIds);
        if (cleanExpected.isEmpty()) {
            return new IrMetrics(true, 1.0, 1.0, List.of());
        }
        Set<String> expectedSet = new LinkedHashSet<>(cleanExpected);
        Set<String> uniqueRetrieved = new LinkedHashSet<>();
        if (retrievedDocIdsOrdered != null) {
            for (String d : retrievedDocIdsOrdered) {
                if (d != null && !d.isBlank()) {
                    uniqueRetrieved.add(d.trim());
                }
            }
        }

        int rank = 0;
        double mrr = 0.0;
        int hitCount = 0;
        for (String doc : uniqueRetrieved) {
            rank++;
            if (expectedSet.contains(doc)) {
                hitCount++;
                if (mrr == 0.0) {
                    mrr = 1.0 / rank;
                }
            }
        }

        List<String> missing = new ArrayList<>();
        for (String exp : expectedSet) {
            if (!uniqueRetrieved.contains(exp)) {
                missing.add(exp);
            }
        }
        boolean hitAtK = hitCount > 0;
        double recallAtK = (double) hitCount / expectedSet.size();
        return new IrMetrics(hitAtK, round4(recallAtK), round4(mrr), missing);
    }

    private record QueryEmbedOutcome(
            float[] vector,
            int inputTokens,
            BigDecimal costUsd,
            CostAccountingStatus costStatus,
            String providerType,
            String modelName) {}

    private QueryEmbedOutcome embedQueryWithUsage(String query, Long providerId, String model) {
        if (providerId == null) {
            return new QueryEmbedOutcome(
                    mockEmbeddingClient.embed(query), 0, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO,
                    ProviderType.MOCK.name(), "mock-embedding-128d");
        }
        ProviderConfigEntity provider = providerService.getEntity(providerId);
        if (ProviderType.MOCK.name().equals(provider.getProviderType())) {
            return new QueryEmbedOutcome(
                    mockEmbeddingClient.embed(query), 0, BigDecimal.ZERO, CostAccountingStatus.KNOWN_ZERO,
                    ProviderType.MOCK.name(), provider.getDefaultModel());
        }
        String apiKey = providerService.decryptApiKey(provider);
        String effModel = (model == null || model.isBlank()) ? provider.getDefaultModel() : model.trim();
        EmbeddingClient.EmbeddingBatchResult res = openAiEmbeddingClient.embedBatchWithUsage(
                provider, apiKey, effModel, List.of(query), Duration.ofSeconds(20));
        return new QueryEmbedOutcome(
                res.vectors().get(0),
                res.inputTokens(),
                res.costUsd(),
                res.costStatus(),
                provider.getProviderType(),
                effModel);
    }

    private Map<Long, float[]> parseChunkVectors(List<RagChunkEntity> chunks, int expectedDim) {
        Map<Long, float[]> map = new HashMap<>(chunks.size());
        for (RagChunkEntity c : chunks) {
            float[] parsed = parseVectorQuietly(c.getEmbeddingJson());
            if (parsed != null && parsed.length == expectedDim) {
                map.put(c.getId(), parsed);
            } else if (expectedDim == MockEmbeddingClient.VECTOR_DIM) {
                String text = (c.getTitle() == null ? "" : c.getTitle() + " ") + (c.getContent() == null ? "" : c.getContent());
                map.put(c.getId(), mockEmbeddingClient.embed(text));
            }
        }
        return map;
    }

    private float[] parseVectorQuietly(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, float[].class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<String> cleanDocIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> clean = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                clean.add(s.trim());
            }
        }
        return new ArrayList<>(clean);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
