package io.tracedelta.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.provider.ProviderService;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.provider.llm.LlmClient;
import io.tracedelta.provider.llm.LlmClientRouter;
import io.tracedelta.provider.llm.LlmErrorType;
import io.tracedelta.provider.llm.LlmMessage;
import io.tracedelta.provider.llm.LlmRequest;
import io.tracedelta.provider.llm.LlmResponse;
import io.tracedelta.runner.CostAccountingStatus;
import io.tracedelta.runner.UsageCategory;
import io.tracedelta.target.CaseSnapshot;
import io.tracedelta.target.EvalTarget;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.target.TargetExecutionContext;
import io.tracedelta.target.TargetExecutionResult;
import io.tracedelta.target.TargetType;
import io.tracedelta.trace.SpanDraft;
import io.tracedelta.trace.SpanKind;
import io.tracedelta.trace.SpanStatus;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class RagTarget implements EvalTarget {

    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是一个严谨的企业级技术知识库问答助手。请严格基于提供的参考片段回答用户问题；若参考片段中没有足够依据，请明确说明未检索到相关信息，不要编造。";

    public static final String DEFAULT_USER_TEMPLATE =
            "参考文档片段：\n{{context}}\n\n请基于以上参考片段回答问题：\n{{question}}";

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    private final RagRetrievalService retrievalService;
    private final LlmClientRouter llmClientRouter;
    private final ProviderService providerService;
    private final ObjectMapper objectMapper;

    public RagTarget(
            RagRetrievalService retrievalService,
            LlmClientRouter llmClientRouter,
            ProviderService providerService,
            ObjectMapper objectMapper) {
        this.retrievalService = retrievalService;
        this.llmClientRouter = llmClientRouter;
        this.providerService = providerService;
        this.objectMapper = objectMapper;
    }

    @Override
    public TargetType type() {
        return TargetType.RAG;
    }

    @Override
    public String rateLimitKey(TargetConfigSnapshot config) {
        return "provider:" + config.providerId();
    }

    @Override
    public TargetExecutionResult execute(TargetExecutionContext context) {
        TargetConfigSnapshot cfg = context.targetConfig();
        CaseSnapshot cs = context.caseSnapshot();
        List<SpanDraft> spans = new ArrayList<>(3);

        String question = extractQuestion(cs.inputJson());
        List<String> expectedDocIds = parseExpectedDocIds(cs.expectedDocIdsJson());

        // 1. RETRIEVAL step
        long retStartMs = System.currentTimeMillis();
        RetrievalMode mode = cfg.ragRetrievalMode() == null
                ? RetrievalMode.HYBRID
                : RetrievalMode.valueOf(cfg.ragRetrievalMode());
        RagRetrievalResult retrieval;
        try {
            retrieval = retrievalService.retrieve(
                    cfg.ragCorpusId(),
                    question,
                    mode,
                    cfg.ragTopK(),
                    cfg.ragHybridAlpha(),
                    cfg.ragEmbeddingProviderId(),
                    cfg.ragEmbeddingModel(),
                    expectedDocIds);
        } catch (Exception ex) {
            long retEndMs = Math.max(retStartMs, System.currentTimeMillis());
            spans.add(new SpanDraft(
                    "rag.retrieve",
                    SpanKind.RETRIEVAL,
                    SpanStatus.ERROR,
                    retStartMs,
                    retEndMs,
                    null,
                    null,
                    null,
                    null,
                    question,
                    null,
                    Map.of("tracedelta.rag.corpus_id", cfg.ragCorpusId(), "tracedelta.rag.mode", mode.name()),
                    "RETRIEVAL_ERROR",
                    ex.getMessage()));
            return new TargetExecutionResult(
                    LlmResponse.failure(retEndMs - retStartMs, LlmErrorType.HTTP_ERROR, "RAG 检索失败: " + ex.getMessage()),
                    spans);
        }
        long retEndMs = Math.max(retStartMs, System.currentTimeMillis());

        String formattedContext = formatContext(retrieval.chunks());
        Map<String, Object> retAttrs = new LinkedHashMap<>();
        retAttrs.put("tracedelta.rag.corpus_id", cfg.ragCorpusId());
        retAttrs.put("tracedelta.rag.corpus_name", cfg.ragCorpusName());
        retAttrs.put("tracedelta.rag.mode", retrieval.mode());
        retAttrs.put("tracedelta.rag.top_k", retrieval.topK());
        retAttrs.put("tracedelta.rag.hybrid_alpha", retrieval.hybridAlpha());
        retAttrs.put("tracedelta.rag.retrieved_doc_ids", retrieval.retrievedDocIds());
        retAttrs.put("tracedelta.rag.retrieved_chunk_keys",
                retrieval.chunks().stream().map(RetrievedChunk::chunkKey).toList());
        retAttrs.put("tracedelta.rag.expected_doc_ids", retrieval.expectedDocIds());
        retAttrs.put("tracedelta.rag.missing_doc_ids", retrieval.missingDocIds());
        if (retrieval.hitAtK() != null) {
            retAttrs.put("tracedelta.rag.hit_at_k", retrieval.hitAtK());
            retAttrs.put("tracedelta.rag.recall_at_k", retrieval.recallAtK());
            retAttrs.put("tracedelta.rag.mrr", retrieval.mrr());
        }

        spans.add(new SpanDraft(
                "rag.retrieve",
                SpanKind.RETRIEVAL,
                SpanStatus.OK,
                retStartMs,
                retEndMs,
                null,
                retrieval.embeddingInputTokens() > 0 ? retrieval.embeddingInputTokens() : null,
                null,
                retrieval.embeddingCostUsd(),
                question,
                formattedContext,
                retAttrs,
                null,
                null));

        List<TargetExecutionResult.AuxiliaryUsage> auxUsages = new ArrayList<>();
        if (retrieval.embeddingInputTokens() > 0
                || retrieval.embeddingCostStatus() == CostAccountingStatus.UNKNOWN
                || (retrieval.embeddingCostUsd() != null && retrieval.embeddingCostUsd().signum() > 0)) {
            auxUsages.add(new TargetExecutionResult.AuxiliaryUsage(
                    UsageCategory.EMBEDDING,
                    retrieval.embeddingProviderType(),
                    retrieval.embeddingModel(),
                    retrieval.embeddingInputTokens(),
                    0,
                    retrieval.embeddingCostUsd(),
                    retrieval.embeddingCostStatus()));
        }

        // 2. PROMPT_RENDER step
        long renderStartMs = System.currentTimeMillis();
        String systemPrompt = (cfg.systemPrompt() == null || cfg.systemPrompt().isBlank())
                ? DEFAULT_SYSTEM_PROMPT
                : cfg.systemPrompt().trim();
        String userTemplate = (cfg.userPromptTemplate() == null || cfg.userPromptTemplate().isBlank())
                ? DEFAULT_USER_TEMPLATE
                : cfg.userPromptTemplate();
        String renderedUser = userTemplate
                .replace("{{context}}", formattedContext)
                .replace("{{question}}", question);
        List<LlmMessage> messages = List.of(
                new LlmMessage("system", systemPrompt),
                new LlmMessage("user", renderedUser));
        long renderEndMs = Math.max(renderStartMs, System.currentTimeMillis());

        String renderedMessagesJson = toJsonQuietly(messages);
        spans.add(new SpanDraft(
                "prompt.render",
                SpanKind.PROMPT_RENDER,
                SpanStatus.OK,
                renderStartMs,
                renderEndMs,
                null,
                null,
                null,
                null,
                cs.inputJson(),
                renderedMessagesJson,
                Map.of("tracedelta.rag.chunk_count", retrieval.chunks().size(), "tracedelta.messages.count", messages.size()),
                null,
                null));

        // 3. LLM_CALL step
        long llmStartMs = System.currentTimeMillis();
        String apiKeyPlain = null;
        if (cfg.providerType() == ProviderType.OPENAI_COMPATIBLE) {
            try {
                ProviderConfigEntity liveProvider = providerService.getEntity(cfg.providerId());
                apiKeyPlain = providerService.decryptApiKey(liveProvider);
            } catch (BizException ex) {
                long llmEndMs = Math.max(llmStartMs, System.currentTimeMillis());
                LlmResponse failure = LlmResponse.failure(
                        0L, LlmErrorType.MALFORMED_RESPONSE, "渠道不可用: " + ex.getMessage());
                spans.add(buildLlmSpan(cfg, context.attemptNo(), renderedMessagesJson, failure, llmStartMs, llmEndMs));
                return new TargetExecutionResult(failure, spans);
            }
        }

        ProviderConfigEntity snapshotProvider = new ProviderConfigEntity();
        snapshotProvider.setId(cfg.providerId());
        snapshotProvider.setName(cfg.providerName());
        snapshotProvider.setProviderType(cfg.providerType().name());
        snapshotProvider.setBaseUrl(cfg.baseUrl());
        snapshotProvider.setDefaultModel(cfg.model());
        snapshotProvider.setPricingJson(cfg.pricingJson());
        snapshotProvider.setMockConfigJson(cfg.mockConfigJson());

        Map<String, String> metadata = new LinkedHashMap<>();
        if (cs.referenceAnswer() != null) {
            metadata.put("referenceAnswer", cs.referenceAnswer());
        }
        // Honest Mock RAG signal: if expected_doc_ids were specified and retrieval missed them, tell MockLlmClient not to cheat
        boolean contextHit = retrieval.hitAtK() == null || Boolean.TRUE.equals(retrieval.hitAtK());
        metadata.put("ragContextHit", String.valueOf(contextHit));

        LlmRequest request = new LlmRequest(
                cfg.model(),
                messages,
                cs.caseKey(),
                context.attemptNo(),
                metadata,
                context.timeout());

        LlmClient client = llmClientRouter.forType(cfg.providerType());
        LlmResponse response = client.chat(snapshotProvider, apiKeyPlain, request);
        long llmEndMs = Math.max(llmStartMs, System.currentTimeMillis());
        spans.add(buildLlmSpan(cfg, context.attemptNo(), renderedMessagesJson, response, llmStartMs, llmEndMs));
        return new TargetExecutionResult(response, spans, auxUsages);
    }

    private SpanDraft buildLlmSpan(
            TargetConfigSnapshot cfg,
            int attemptNo,
            String renderedMessagesJson,
            LlmResponse response,
            long startMs,
            long endMs) {
        boolean ok = response.errorType() == LlmErrorType.NONE;
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("gen_ai.system", cfg.providerType().name().toLowerCase(Locale.ROOT));
        attrs.put("gen_ai.operation.name", "chat");
        attrs.put("gen_ai.request.model", cfg.model());
        attrs.put("gen_ai.usage.input_tokens", response.inputTokens());
        attrs.put("gen_ai.usage.output_tokens", response.outputTokens());
        attrs.put("tracedelta.provider_name", cfg.providerName());
        attrs.put("tracedelta.attempt_no", attemptNo);
        if (response.ttftMs() != null) {
            attrs.put("tracedelta.ttft_ms", response.ttftMs());
        }
        return new SpanDraft(
                "gen_ai.chat",
                SpanKind.LLM_CALL,
                ok ? SpanStatus.OK : SpanStatus.ERROR,
                startMs,
                endMs,
                response.ttftMs(),
                response.inputTokens(),
                response.outputTokens(),
                response.estimatedCost(),
                renderedMessagesJson,
                ok ? response.content() : null,
                attrs,
                ok ? null : response.errorType().name(),
                ok ? null : response.errorMessage());
    }

    private String extractQuestion(String inputJson) {
        if (inputJson == null || inputJson.isBlank()) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(inputJson);
            if (node.isObject()) {
                if (node.hasNonNull("question")) {
                    return node.get("question").asText();
                }
                if (node.hasNonNull("query")) {
                    return node.get("query").asText();
                }
                Iterator<JsonNode> it = node.elements();
                while (it.hasNext()) {
                    JsonNode val = it.next();
                    if (val.isTextual() && !val.asText().isBlank()) {
                        return val.asText();
                    }
                }
            }
            return node.asText();
        } catch (Exception ex) {
            return inputJson;
        }
    }

    private List<String> parseExpectedDocIds(String expectedDocIdsJson) {
        if (expectedDocIdsJson == null || expectedDocIdsJson.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = objectMapper.readValue(expectedDocIdsJson, STRING_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String formatContext(List<RetrievedChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return "（未检索到相关文档片段）";
        }
        StringBuilder sb = new StringBuilder();
        for (RetrievedChunk c : chunks) {
            sb.append("[").append(c.docId()).append(" | ").append(c.title())
                    .append(" | score=").append(c.score()).append("]\n")
                    .append(c.content()).append("\n\n");
        }
        return sb.toString().trim();
    }

    private String toJsonQuietly(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return String.valueOf(obj);
        }
    }
}
