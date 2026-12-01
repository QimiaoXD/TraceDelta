package io.tracedelta.rag;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.dataset.DatasetCaseInput;
import io.tracedelta.dataset.DatasetEntity;
import io.tracedelta.dataset.DatasetImportParser;
import io.tracedelta.dataset.DatasetMapper;
import io.tracedelta.dataset.DatasetService;
import io.tracedelta.dataset.DatasetVersionEntity;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.provider.ProviderService;
import io.tracedelta.provider.ProviderType;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RagCorpusService {

    public static final String BUILTIN_CORPUS_NAME = "TraceDelta 内置中文技术知识库";
    public static final String BUILTIN_DATASET_NAME = "中文 RAG 基准测试集（内置 20 题）";

    private static final String BUILTIN_CORPUS_PATH = "rag/builtin-zh-tech-corpus.json";
    private static final String BUILTIN_DATASET_PATH = "rag/builtin-zh-rag-dataset.jsonl";
    private static final int EMBEDDING_BATCH_SIZE = 16;

    private final RagCorpusMapper corpusMapper;
    private final RagChunkMapper chunkMapper;
    private final ChineseTextChunker chunker;
    private final MockEmbeddingClient mockEmbeddingClient;
    private final OpenAiCompatibleEmbeddingClient openAiEmbeddingClient;
    private final ProviderService providerService;
    private final DatasetMapper datasetMapper;
    private final DatasetService datasetService;
    private final DatasetImportParser importParser;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public RagCorpusService(
            RagCorpusMapper corpusMapper,
            RagChunkMapper chunkMapper,
            ChineseTextChunker chunker,
            MockEmbeddingClient mockEmbeddingClient,
            OpenAiCompatibleEmbeddingClient openAiEmbeddingClient,
            ProviderService providerService,
            DatasetMapper datasetMapper,
            DatasetService datasetService,
            DatasetImportParser importParser,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper) {
        this.corpusMapper = corpusMapper;
        this.chunkMapper = chunkMapper;
        this.chunker = chunker;
        this.mockEmbeddingClient = mockEmbeddingClient;
        this.openAiEmbeddingClient = openAiEmbeddingClient;
        this.providerService = providerService;
        this.datasetMapper = datasetMapper;
        this.datasetService = datasetService;
        this.importParser = importParser;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public BootstrapBuiltinRagView bootstrapBuiltin() {
        RagCorpusEntity corpus = corpusMapper.selectOne(
                new LambdaQueryWrapper<RagCorpusEntity>()
                        .eq(RagCorpusEntity::getName, BUILTIN_CORPUS_NAME));
        if (corpus == null) {
            List<CreateRagCorpusRequest.DocumentInput> docs = loadBuiltinDocuments();
            corpus = createCorpusInternal(
                    BUILTIN_CORPUS_NAME,
                    "随仓库提供的 24 篇中文软件工程与 AI 质量保障技术文档，用于零费用演示与论文 E4 对照实验。",
                    true,
                    ChineseTextChunker.DEFAULT_CHUNK_SIZE,
                    ChineseTextChunker.DEFAULT_CHUNK_OVERLAP,
                    null,
                    "mock-hash-128d",
                    docs);
        }

        DatasetEntity dataset = datasetMapper.selectOne(
                new LambdaQueryWrapper<DatasetEntity>()
                        .eq(DatasetEntity::getName, BUILTIN_DATASET_NAME));
        int versionNo;
        int caseCount;
        if (dataset == null) {
            String jsonl = loadClasspathText(BUILTIN_DATASET_PATH);
            List<DatasetCaseInput> cases = importParser.parse("JSONL", jsonl);
            dataset = datasetService.create(
                    BUILTIN_DATASET_NAME,
                    "配套内置中文技术知识库的 20 道问答评测基准题（含标准答案、expected_doc_ids 与规则断言）。");
            DatasetVersionEntity ver = datasetService.importVersion(dataset.getId(), cases, "内置中文 RAG 基准 v1");
            versionNo = ver.getVersionNo();
            caseCount = ver.getCaseCount();
        } else {
            List<DatasetVersionEntity> versions = datasetService.listVersions(dataset.getId());
            if (versions.isEmpty()) {
                String jsonl = loadClasspathText(BUILTIN_DATASET_PATH);
                List<DatasetCaseInput> cases = importParser.parse("JSONL", jsonl);
                DatasetVersionEntity ver = datasetService.importVersion(dataset.getId(), cases, "内置中文 RAG 基准 v1");
                versionNo = ver.getVersionNo();
                caseCount = ver.getCaseCount();
            } else {
                DatasetVersionEntity latest = versions.get(0);
                versionNo = latest.getVersionNo();
                caseCount = latest.getCaseCount();
            }
        }

        return new BootstrapBuiltinRagView(
                RagCorpusView.fromEntity(corpus),
                dataset.getId(),
                dataset.getName(),
                versionNo,
                caseCount);
    }

    public RagCorpusView createCorpus(CreateRagCorpusRequest request) {
        if (request == null || request.name() == null || request.name().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "知识库名称不能为空");
        }
        if (request.documents() == null || request.documents().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "文档列表不能为空");
        }
        int chunkSize = request.chunkSize() == null ? ChineseTextChunker.DEFAULT_CHUNK_SIZE : request.chunkSize();
        int chunkOverlap = request.chunkOverlap() == null ? ChineseTextChunker.DEFAULT_CHUNK_OVERLAP : request.chunkOverlap();
        if (chunkSize < 40 || chunkSize > 2000) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "chunkSize 必须在 40 到 2000 之间");
        }
        if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "chunkOverlap 必须小于 chunkSize 且非负");
        }
        RagCorpusEntity entity = createCorpusInternal(
                request.name().trim(),
                trimOrNull(request.description()),
                false,
                chunkSize,
                chunkOverlap,
                request.embeddingProviderId(),
                trimOrNull(request.embeddingModel()),
                request.documents());
        return RagCorpusView.fromEntity(entity);
    }

    public List<RagCorpusView> listCorpora() {
        return corpusMapper.selectList(
                        new LambdaQueryWrapper<RagCorpusEntity>().orderByDesc(RagCorpusEntity::getBuiltin)
                                .orderByDesc(RagCorpusEntity::getId))
                .stream()
                .map(RagCorpusView::fromEntity)
                .toList();
    }

    public RagCorpusView getCorpus(Long id) {
        return RagCorpusView.fromEntity(getCorpusOrThrow(id));
    }

    public RagCorpusEntity getEntity(Long id) {
        return getCorpusOrThrow(id);
    }

    public List<RagChunkView> listChunks(Long corpusId) {
        getCorpusOrThrow(corpusId);
        return chunkMapper.findByCorpusIdOrdered(corpusId).stream()
                .map(RagChunkView::fromEntity)
                .toList();
    }

    public RagCorpusView reindexEmbeddings(Long corpusId, ReindexRagCorpusRequest request) {
        RagCorpusEntity corpus = getCorpusOrThrow(corpusId);
        List<RagChunkEntity> chunks = chunkMapper.findByCorpusIdOrdered(corpusId);
        Long providerId = request == null ? null : request.embeddingProviderId();
        String model = request == null ? null : trimOrNull(request.embeddingModel());

        List<String> texts = chunks.stream()
                .map(c -> (c.getTitle() == null ? "" : c.getTitle() + "\n") + c.getContent())
                .toList();
        List<float[]> vectors = computeEmbeddings(texts, providerId, model);

        String effectiveModel = resolveModelLabel(providerId, model);
        LocalDateTime now = LocalDateTime.now();
        transactionTemplate.executeWithoutResult(status -> {
            for (int i = 0; i < chunks.size(); i++) {
                RagChunkEntity c = chunks.get(i);
                float[] v = vectors.get(i);
                c.setEmbeddingJson(writeVectorJson(v));
                c.setEmbeddingDim(v.length);
                chunkMapper.updateById(c);
            }
            corpus.setEmbeddingProviderId(providerId);
            corpus.setEmbeddingModel(effectiveModel);
            corpus.setIndexedAt(now);
            corpus.setUpdatedAt(now);
            corpusMapper.updateById(corpus);
        });
        return RagCorpusView.fromEntity(corpus);
    }

    public void deleteCorpus(Long id) {
        transactionTemplate.executeWithoutResult(status -> {
            getCorpusOrThrow(id);
            chunkMapper.deleteByCorpusId(id);
            corpusMapper.deleteById(id);
        });
    }

    private RagCorpusEntity createCorpusInternal(
            String name,
            String description,
            boolean builtin,
            int chunkSize,
            int chunkOverlap,
            Long embeddingProviderId,
            String embeddingModel,
            List<CreateRagCorpusRequest.DocumentInput> documents) {
        Set<String> seenDocIds = new HashSet<>();
        List<RagChunkEntity> chunkDrafts = new ArrayList<>();
        List<String> textsToEmbed = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (CreateRagCorpusRequest.DocumentInput doc : documents) {
            if (doc == null || doc.docId() == null || doc.docId().isBlank() || doc.content() == null || doc.content().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "文档 docId 与 content 不能为空");
            }
            String docId = doc.docId().trim();
            if (!seenDocIds.add(docId)) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "文档 docId 重复: " + docId);
            }
            String title = doc.title() == null || doc.title().isBlank() ? docId : doc.title().trim();
            List<String> pieces = chunker.chunk(doc.content(), chunkSize, chunkOverlap);
            for (int i = 0; i < pieces.size(); i++) {
                String piece = pieces.get(i);
                RagChunkEntity chunk = new RagChunkEntity();
                chunk.setDocId(docId);
                chunk.setChunkKey(docId + "#c" + i);
                chunk.setTitle(title);
                chunk.setContent(piece);
                chunk.setCharCount(piece.length());
                chunk.setCreatedAt(now);
                chunkDrafts.add(chunk);
                textsToEmbed.add(title + "\n" + piece);
            }
        }

        List<float[]> vectors = computeEmbeddings(textsToEmbed, embeddingProviderId, embeddingModel);
        for (int i = 0; i < chunkDrafts.size(); i++) {
            float[] v = vectors.get(i);
            chunkDrafts.get(i).setEmbeddingJson(writeVectorJson(v));
            chunkDrafts.get(i).setEmbeddingDim(v.length);
        }

        String effectiveModel = resolveModelLabel(embeddingProviderId, embeddingModel);

        try {
            return transactionTemplate.execute(status -> {
                RagCorpusEntity corpus = new RagCorpusEntity();
                corpus.setName(name);
                corpus.setDescription(description);
                corpus.setBuiltin(builtin);
                corpus.setChunkSize(chunkSize);
                corpus.setChunkOverlap(chunkOverlap);
                corpus.setEmbeddingProviderId(embeddingProviderId);
                corpus.setEmbeddingModel(effectiveModel);
                corpus.setDocumentCount(documents.size());
                corpus.setChunkCount(chunkDrafts.size());
                corpus.setIndexedAt(now);
                corpus.setCreatedAt(now);
                corpus.setUpdatedAt(now);
                corpusMapper.insert(corpus);

                for (RagChunkEntity c : chunkDrafts) {
                    c.setCorpusId(corpus.getId());
                    chunkMapper.insert(c);
                }
                return corpus;
            });
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.INVALID_STATE, "知识库名称已存在: " + name);
        }
    }

    private List<float[]> computeEmbeddings(List<String> texts, Long providerId, String model) {
        if (texts.isEmpty()) {
            return List.of();
        }
        if (providerId == null) {
            return mockEmbeddingClient.embedBatch(null, null, "mock-hash-128d", texts, Duration.ofSeconds(10));
        }
        ProviderConfigEntity provider = providerService.getEntity(providerId);
        if (ProviderType.MOCK.name().equals(provider.getProviderType())) {
            return mockEmbeddingClient.embedBatch(provider, null, model, texts, Duration.ofSeconds(10));
        }
        String apiKey = providerService.decryptApiKey(provider);
        List<float[]> all = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i += EMBEDDING_BATCH_SIZE) {
            List<String> slice = texts.subList(i, Math.min(texts.size(), i + EMBEDDING_BATCH_SIZE));
            all.addAll(openAiEmbeddingClient.embedBatch(provider, apiKey, model, slice, Duration.ofSeconds(30)));
        }
        return all;
    }

    private String resolveModelLabel(Long providerId, String model) {
        if (providerId == null) {
            return "mock-hash-128d";
        }
        ProviderConfigEntity provider = providerService.getEntity(providerId);
        if (ProviderType.MOCK.name().equals(provider.getProviderType())) {
            return "mock-hash-128d";
        }
        return (model != null && !model.isBlank()) ? model.trim() : provider.getDefaultModel();
    }

    private List<CreateRagCorpusRequest.DocumentInput> loadBuiltinDocuments() {
        try {
            String json = loadClasspathText(BUILTIN_CORPUS_PATH);
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("加载内置中文技术知识库失败: " + ex.getMessage(), ex);
        }
    }

    private String loadClasspathText(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("读取内置资源失败 " + path + ": " + ex.getMessage(), ex);
        }
    }

    private RagCorpusEntity getCorpusOrThrow(Long id) {
        RagCorpusEntity entity = corpusMapper.selectById(id);
        if (entity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "RAG 知识库不存在: " + id);
        }
        return entity;
    }

    private String writeVectorJson(float[] vec) {
        try {
            return objectMapper.writeValueAsString(vec);
        } catch (Exception ex) {
            throw new IllegalStateException("序列化向量失败: " + ex.getMessage(), ex);
        }
    }

    private static String trimOrNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
