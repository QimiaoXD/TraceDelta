package io.tracedelta.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RagRetrievalEngineTest {

    private final ChineseBigramTokenizer tokenizer = new ChineseBigramTokenizer();
    private final ChineseTextChunker chunker = new ChineseTextChunker();
    private final Bm25Retriever bm25Retriever = new Bm25Retriever(tokenizer);
    private final MockEmbeddingClient mockEmbeddingClient = new MockEmbeddingClient(tokenizer);
    private final VectorRetriever vectorRetriever = new VectorRetriever();
    private final HybridRetriever hybridRetriever = new HybridRetriever();

    @Test
    void tokenizesChineseBigramsAndAsciiTermsAndChunksWithOverlap() {
        List<String> tokens = tokenizer.tokenize("Java 21 虚拟线程支持高并发 I/O！");
        assertThat(tokens).contains("java", "21", "虚拟", "拟线", "线程", "高并", "并发");

        String longText = "第一段介绍 Java 21 虚拟线程由 JVM 调度，适合阻塞 I/O 场景。"
                + "第二段说明虚拟线程遇到 synchronized 内部阻塞时可能发生 carrier thread pinning。"
                + "第三段强调通过三级并发控制（全局 Semaphore、Run Semaphore、Redis 令牌桶）限制上游压力。";
        List<String> chunks = chunker.chunk(longText, 45, 10);
        assertThat(chunks.size()).isGreaterThanOrEqualTo(3);
        assertThat(chunks).allSatisfy(c -> assertThat(c).isNotBlank());
    }

    @Test
    void ranksDocumentsCorrectlyWithBm25VectorAndHybridAndComputesIrMetrics() {
        RagChunkEntity c1 = chunk(1L, "doc-vt", "doc-vt#c0", "Java 虚拟线程",
                "Java 21 虚拟线程由 JVM 挂载在载体线程上执行，遇到阻塞 I/O 自动卸载，适合高并发评测调度。");
        RagChunkEntity c2 = chunk(2L, "doc-redis", "doc-redis#c0", "Redis 令牌桶",
                "Redis Lua 脚本原子实现令牌桶限流，支持突发流量并在 Redis 不可用时降级为本机内存令牌桶。");
        RagChunkEntity c3 = chunk(3L, "doc-ssrf", "doc-ssrf#c0", "SSRF 安全防护",
                "HttpTarget 默认拦截回环地址 127.0.0.1、私网网段与 3xx 重定向，防止 SSRF 攻击。");
        List<RagChunkEntity> corpus = List.of(c1, c2, c3);

        // BM25
        Map<Long, Double> bm25Scores = bm25Retriever.scoreAll("Redis Lua 令牌桶限流降级", corpus);
        assertThat(bm25Scores.get(2L)).isGreaterThan(bm25Scores.get(1L));
        assertThat(bm25Scores.get(2L)).isGreaterThan(bm25Scores.get(3L));

        // Mock deterministic embedding + cosine similarity
        float[] qVec = mockEmbeddingClient.embed("拦截回环地址与私网网段防 SSRF 攻击");
        assertThat(qVec).hasSize(MockEmbeddingClient.VECTOR_DIM);
        float[] v1 = mockEmbeddingClient.embed(c1.getTitle() + " " + c1.getContent());
        float[] v2 = mockEmbeddingClient.embed(c2.getTitle() + " " + c2.getContent());
        float[] v3 = mockEmbeddingClient.embed(c3.getTitle() + " " + c3.getContent());

        double sim1 = vectorRetriever.cosineSimilarity(qVec, v1);
        double sim2 = vectorRetriever.cosineSimilarity(qVec, v2);
        double sim3 = vectorRetriever.cosineSimilarity(qVec, v3);
        assertThat(sim3).isGreaterThan(sim1);
        assertThat(sim3).isGreaterThan(sim2);

        // Hybrid fusion
        Map<Long, Double> vecScores = Map.of(1L, sim1, 2L, sim2, 3L, sim3);
        Map<Long, Double> bm25Ssrf = bm25Retriever.scoreAll("SSRF 回环 私网", corpus);
        Map<Long, Double> hybrid = hybridRetriever.fuse(bm25Ssrf, vecScores, 0.5);
        assertThat(hybrid.get(3L)).isGreaterThan(hybrid.get(1L));
        assertThat(hybrid.get(3L)).isGreaterThan(hybrid.get(2L));

        // IR metrics math: expected = [doc-redis, doc-vt], retrieved order = [doc-ssrf, doc-redis, doc-vt]
        RagRetrievalService.IrMetrics metrics = RagRetrievalService.computeIrMetrics(
                List.of("doc-ssrf", "doc-redis", "doc-vt"),
                List.of("doc-redis", "doc-vt"));
        assertThat(metrics.hitAtK()).isTrue();
        assertThat(metrics.recallAtK()).isCloseTo(1.0, within(1e-6));
        assertThat(metrics.mrr()).isCloseTo(0.5, within(1e-6)); // first relevant at rank 2 -> 1/2
        assertThat(metrics.missingDocIds()).isEmpty();

        RagRetrievalService.IrMetrics partial = RagRetrievalService.computeIrMetrics(
                List.of("doc-ssrf", "doc-redis"),
                List.of("doc-redis", "doc-vt"));
        assertThat(partial.hitAtK()).isTrue();
        assertThat(partial.recallAtK()).isCloseTo(0.5, within(1e-6));
        assertThat(partial.missingDocIds()).containsExactly("doc-vt");
    }

    private RagChunkEntity chunk(Long id, String docId, String key, String title, String content) {
        RagChunkEntity e = new RagChunkEntity();
        e.setId(id);
        e.setCorpusId(1L);
        e.setDocId(docId);
        e.setChunkKey(key);
        e.setTitle(title);
        e.setContent(content);
        e.setCharCount(content.length());
        return e;
    }
}
