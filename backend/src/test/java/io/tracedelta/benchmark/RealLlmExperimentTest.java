package io.tracedelta.benchmark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.runner.EvalRunDetailView;
import io.tracedelta.runner.EvalRunService;
import io.tracedelta.runner.EvalRunStatus;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Controlled live real-LLM empirical benchmark (E5: Controlled Bare vs RAG + Isolated Judge Impact).
 *
 * <p>Experimental design (eliminating confounding variables):
 * <ol>
 *   <li>Group A (Bare PROMPT + Rules only) x R rounds with explicit {@code userPromptTemplate} verified from snapshot.</li>
 *   <li>Group B (RAG HYBRID + Rules only) x R rounds — identical rules, model, and round count to isolate pure RAG gain.</li>
 *   <li>Group C (RAG HYBRID + Rules + LLM-as-a-Judge) x R rounds — isolates Judge impact and reports TARGET vs JUDGE split tokens/cost.</li>
 *   <li>Group D (L2 Offline RESCORE): Rule-only ({@code KNOWN_ZERO}, $0) vs Judge-only rescore.</li>
 * </ol>
 *
 * <p>Requires {@code TRACEDELTA_LIVE_API_KEY}; automatically skipped when absent. Never logs or writes credentials.
 * Run command:
 * {@code TRACEDELTA_LIVE_API_KEY=... mvn -f backend/pom.xml test -Pbenchmark-live -Dbenchmark.writeReport=true}
 */
@Tag("benchmark-live")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RealLlmExperimentTest {

    static final String BARE_USER_PROMPT_TEMPLATE = "请用简洁准确的中文回答以下软件工程问题：\n{{question}}";

    private static final boolean WRITE_DOCS_REPORT =
            Boolean.parseBoolean(System.getProperty("benchmark.writeReport", "false"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunService evalRunService;

    @Test
    void runsControlledLiveLlmExperiment() throws Exception {
        String apiKey = System.getenv("TRACEDELTA_LIVE_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(),
                "TRACEDELTA_LIVE_API_KEY not provided; skipping paid live LLM benchmark");

        String baseUrl = envOrDefault("TRACEDELTA_LIVE_BASE_URL", "https://api.deepseek.com/v1");
        String model = envOrDefault("TRACEDELTA_LIVE_MODEL", "deepseek-chat");
        int rounds = Integer.parseInt(envOrDefault("TRACEDELTA_LIVE_ROUNDS", "3"));
        String pricingJson = "{\"inputPer1k\":0.00028,\"outputPer1k\":0.00042}";

        String token = loginAsAdmin(mockMvc, objectMapper);
        long providerId = createOpenAiProvider(
                mockMvc, objectMapper, token, "live-" + model, baseUrl, apiKey, model, pricingJson);

        String report = executeControlledPipeline(
                mockMvc,
                objectMapper,
                evalRunService,
                token,
                providerId,
                model,
                baseUrl,
                rounds,
                6,
                5.0,
                6,
                45_000L,
                "inputPer1k=$0.00028, outputPer1k=$0.00042");

        System.out.println("\n==================== TRACEDELTA CONTROLLED E5 REPORT ====================");
        System.out.println(report);
        System.out.println("=========================================================================\n");

        Path targetReport = Path.of("target", "benchmark-results", "e5-controlled-live-latest.md");
        Files.createDirectories(targetReport.getParent());
        Files.writeString(targetReport, report, StandardCharsets.UTF_8);

        if (WRITE_DOCS_REPORT) {
            Path docsReport = Path.of("..", "docs", "experiments", "results", "e5-controlled-live-latest.md").normalize();
            Files.createDirectories(docsReport.getParent());
            Files.writeString(docsReport, report, StandardCharsets.UTF_8);
        }
    }

    static String executeControlledPipeline(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            EvalRunService evalRunService,
            String token,
            long providerId,
            String modelLabel,
            String endpointLabel,
            int rounds,
            int concurrency,
            double rateLimitPerSec,
            int rateLimitBurst,
            long timeoutMs,
            String pricingNote) throws Exception {

        // 1. Bootstrap built-in 24-doc Chinese corpus + 20-case gold dataset
        MvcResult bootRes = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode boot = objectMapper.readTree(bootRes.getResponse().getContentAsString()).path("data");
        long corpusId = boot.path("corpus").path("id").asLong();
        long datasetId = boot.path("datasetId").asLong();

        // Group A: Bare PROMPT + Rules only x R rounds
        List<ControlledRoundStats> bareRounds = new ArrayList<>();
        for (int r = 1; r <= rounds; r++) {
            long startNs = System.nanoTime();
            Map<String, Object> req = buildPromptRunBody(
                    "e5-bare-rules-r" + r, datasetId, 1, providerId, concurrency,
                    rateLimitPerSec, rateLimitBurst, timeoutMs);
            long runId = startAndAwaitRun(mockMvc, objectMapper, evalRunService, token, req);
            double wallSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
            JsonNode detail = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId);

            // Explicitly assert userPromptTemplate actually took effect in the frozen run snapshot!
            JsonNode targetSnap = objectMapper.readTree(detail.path("targetConfigSnapshotJson").asText());
            assertThat(targetSnap.path("userPromptTemplate").asText()).isEqualTo(BARE_USER_PROMPT_TEMPLATE);

            bareRounds.add(collectRoundStats(r, runId, wallSec, detail, null, null));
        }

        // Group B: RAG HYBRID + Rules only x R rounds (exact same rules, model, round count as Group A)
        List<ControlledRoundStats> ragRulesRounds = new ArrayList<>();
        for (int r = 1; r <= rounds; r++) {
            long startNs = System.nanoTime();
            Map<String, Object> req = buildRagRunBody(
                    "e5-rag-rules-r" + r, datasetId, 1, providerId, corpusId,
                    "HYBRID", 3, 0.5, true, false, concurrency, rateLimitPerSec, rateLimitBurst, timeoutMs);
            long runId = startAndAwaitRun(mockMvc, objectMapper, evalRunService, token, req);
            double wallSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
            JsonNode detail = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId);
            JsonNode ragMetrics = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId + "/rag-metrics");
            ragRulesRounds.add(collectRoundStats(r, runId, wallSec, detail, null, ragMetrics));
        }

        // Group C: RAG HYBRID + Rules + LLM-as-a-Judge x R rounds (isolates Judge impact & split cost)
        List<ControlledRoundStats> ragJudgeRounds = new ArrayList<>();
        for (int r = 1; r <= rounds; r++) {
            long startNs = System.nanoTime();
            Map<String, Object> req = buildRagRunBody(
                    "e5-rag-rules-judge-r" + r, datasetId, 1, providerId, corpusId,
                    "HYBRID", 3, 0.5, true, true, concurrency, rateLimitPerSec, rateLimitBurst, timeoutMs);
            long runId = startAndAwaitRun(mockMvc, objectMapper, evalRunService, token, req);
            double wallSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
            JsonNode detail = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId);
            JsonNode breakdown = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId + "/score-breakdown");
            JsonNode ragMetrics = getJson(mockMvc, objectMapper, token, "/api/runs/" + runId + "/rag-metrics");
            ControlledRoundStats stats = collectRoundStats(r, runId, wallSec, detail, breakdown, ragMetrics);

            // Unified accounting invariant: total == target + judge + embedding
            assertThat(stats.judgeTokens()).isGreaterThan(0L);
            assertThat(stats.totalTokens()).isEqualTo(stats.targetTokens() + stats.judgeTokens() + stats.embeddingTokens());
            ragJudgeRounds.add(stats);
        }

        // Strictly comparable Diff: Group A (r1) vs Group B (r1) — identical rule-only scoring configuration!
        JsonNode ragVsBareDiff = createDiff(
                mockMvc, objectMapper, token, "E5 Controlled Bare vs RAG (Rules-Only)",
                bareRounds.get(0).runId(), ragRulesRounds.get(0).runId());
        assertThat(ragVsBareDiff.path("scoringConfigCompatible").asBoolean()).isTrue();
        assertThat(ragVsBareDiff.path("pairedCoverageRatio").asDouble()).isEqualTo(1.0);

        // Group D: L2 Offline RESCORE on Group B (r1) — Rule-only (KNOWN_ZERO) vs Judge rescore
        long ruleRescoreStart = System.nanoTime();
        long ruleRescoreId = startAndAwaitRescore(
                mockMvc, objectMapper, evalRunService, token, ragRulesRounds.get(0).runId(),
                "e5-l2-rescore-rules", true, false, null);
        double ruleRescoreSec = (System.nanoTime() - ruleRescoreStart) / 1_000_000_000.0;
        JsonNode ruleRescore = getJson(mockMvc, objectMapper, token, "/api/runs/" + ruleRescoreId);
        assertThat(ruleRescore.path("totalInputTokens").asLong()).isEqualTo(0L);
        assertThat(ruleRescore.path("totalOutputTokens").asLong()).isEqualTo(0L);
        assertThat(ruleRescore.path("costAccountingStatus").asText()).isEqualTo("KNOWN_ZERO");

        long judgeRescoreStart = System.nanoTime();
        long judgeRescoreId = startAndAwaitRescore(
                mockMvc, objectMapper, evalRunService, token, ragRulesRounds.get(0).runId(),
                "e5-l2-rescore-judge", true, true, providerId);
        double judgeRescoreSec = (System.nanoTime() - judgeRescoreStart) / 1_000_000_000.0;
        JsonNode judgeRescore = getJson(mockMvc, objectMapper, token, "/api/runs/" + judgeRescoreId);
        assertThat(judgeRescore.path("targetInputTokens").asLong()).isEqualTo(0L);
        assertThat(judgeRescore.path("judgeInputTokens").asLong()).isGreaterThan(0L);

        StringBuilder md = new StringBuilder();
        md.append("# TraceDelta 严格控制变量大模型实测报告（E5：").append(modelLabel).append("）\n\n");
        md.append("- 采集时间：`").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("`\n");
        md.append("- 模型与端点：`").append(modelLabel).append("`（`").append(endpointLabel).append("`）\n");
        md.append("- 评测集：内置 24 篇中文技术语料 × 20 题测试集（每组重复 `").append(rounds).append("` 轮）\n");
        md.append("- 裸答模板验证：`userPromptTemplate` 已从冻结快照校验生效\n");
        md.append("- 费用计量口径：V8 统一账本（目标 + 重试 + Judge + Embedding 分项核算；").append(pricingNote).append("）\n\n");

        md.append("## 1. 三组严格对照汇总（均值 ± 标准差）\n\n");
        md.append("| 实验组 | 轮次 | 综合通过率 | 平均质量分 | Judge 通过率 / 均分 | 平均延迟 (ms) | 目标 Tokens | Judge Tokens | 总 Tokens | 目标费用 ($) | Judge 费用 ($) | 总费用 ($) | 费用口径 |\n");
        md.append("|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---|\n");
        appendSummaryRow(md, "A. Bare PROMPT（仅规则）", bareRounds);
        appendSummaryRow(md, "B. RAG HYBRID（仅规则）", ragRulesRounds);
        appendSummaryRow(md, "C. RAG HYBRID（规则 + Judge）", ragJudgeRounds);

        md.append("\n## 2. 严格同口径 Diff：A（裸答+规则）vs B（RAG+规则）\n\n");
        md.append(String.format(Locale.ROOT,
                "- 评分配置兼容性：`%s`，配对覆盖率：`%.2f%%`\n",
                ragVsBareDiff.path("scoringConfigCompatible").asBoolean(),
                ragVsBareDiff.path("pairedCoverageRatio").asDouble() * 100.0));
        md.append(String.format(Locale.ROOT,
                "- 可比交集通过率变化：`%+.4f`（基准 `%.4f` → 候选 `%.4f`）\n",
                ragVsBareDiff.path("fairPassRateDelta").asDouble(),
                ragVsBareDiff.path("fairBasePassRate").asDouble(),
                ragVsBareDiff.path("fairCandidatePassRate").asDouble()));
        md.append(String.format(Locale.ROOT,
                "- 五维退化统计：`F=%d Q=%d P=%d C=%d R=%d`\n\n",
                ragVsBareDiff.path("functionalRegressions").asInt(),
                ragVsBareDiff.path("qualityRegressions").asInt(),
                ragVsBareDiff.path("performanceRegressions").asInt(),
                ragVsBareDiff.path("costRegressions").asInt(),
                ragVsBareDiff.path("reliabilityRegressions").asInt()));

        md.append("## 3. L2 离线重评（`RESCORE`）对照（复用 B 组第 1 轮历史输出）\n\n");
        md.append("| 重评类型 | 目标 Tokens | Judge Tokens | 总费用 ($) | 费用口径 | 耗时 (s) |\n");
        md.append("|---|---:|---:|---:|---|---:|\n");
        md.append(String.format(Locale.ROOT, "| 纯规则重评（`RESCORE`） | 0 | 0 | %s | `%s` | %.3f |\n",
                ruleRescore.path("totalCostUsd").asText("0"),
                ruleRescore.path("costAccountingStatus").asText(),
                ruleRescoreSec));
        md.append(String.format(Locale.ROOT, "| 规则 + Judge 重评（`RESCORE`） | 0 | %d | %s | `%s` | %.3f |\n",
                judgeRescore.path("judgeInputTokens").asLong() + judgeRescore.path("judgeOutputTokens").asLong(),
                judgeRescore.path("totalCostUsd").asText("0"),
                judgeRescore.path("costAccountingStatus").asText(),
                judgeRescoreSec));

        return md.toString();
    }

    record ControlledRoundStats(
            int round,
            long runId,
            double wallSec,
            int succeeded,
            int failed,
            double passRate,
            double avgQualityScore,
            Double judgePassRate,
            Double judgeAvgScore,
            Double hitAt3,
            Double recallAt3,
            Double mrr,
            long avgLatencyMs,
            long p95LatencyMs,
            long targetTokens,
            long judgeTokens,
            long embeddingTokens,
            long totalTokens,
            BigDecimal targetCostUsd,
            BigDecimal judgeCostUsd,
            BigDecimal totalCostUsd,
            String costAccountingStatus) {}

    private static ControlledRoundStats collectRoundStats(
            int round, long runId, double wallSec, JsonNode detail, JsonNode breakdown, JsonNode ragMetrics) {
        Double judgePass = null;
        Double judgeAvg = null;
        if (breakdown != null && breakdown.isArray()) {
            for (JsonNode item : breakdown) {
                if ("llm_judge".equals(item.path("evaluatorType").asText())) {
                    assertThat(item.path("totalCount").asLong()).isGreaterThan(0L);
                    judgePass = item.path("passRate").asDouble();
                    judgeAvg = item.path("avgScore").asDouble();
                }
            }
        }
        long targetTok = detail.path("targetInputTokens").asLong() + detail.path("targetOutputTokens").asLong();
        long judgeTok = detail.path("judgeInputTokens").asLong() + detail.path("judgeOutputTokens").asLong();
        long embTok = detail.path("embeddingInputTokens").asLong();
        long totalTok = detail.path("totalInputTokens").asLong() + detail.path("totalOutputTokens").asLong();
        return new ControlledRoundStats(
                round,
                runId,
                wallSec,
                detail.path("succeededCases").asInt(),
                detail.path("failedCases").asInt(),
                detail.path("passRate").asDouble(),
                detail.path("avgQualityScore").asDouble(),
                judgePass,
                judgeAvg,
                ragMetrics == null ? null : ragMetrics.path("hitRateAtK").asDouble(),
                ragMetrics == null ? null : ragMetrics.path("avgRecallAtK").asDouble(),
                ragMetrics == null ? null : ragMetrics.path("mrr").asDouble(),
                detail.path("avgLatencyMs").asLong(),
                detail.path("p95LatencyMs").asLong(),
                targetTok,
                judgeTok,
                embTok,
                totalTok,
                detail.path("targetCostUsd").decimalValue(),
                detail.path("judgeCostUsd").decimalValue(),
                detail.path("totalCostUsd").decimalValue(),
                detail.path("costAccountingStatus").asText());
    }

    private static void appendSummaryRow(StringBuilder md, String label, List<ControlledRoundStats> list) {
        double[] pass = list.stream().mapToDouble(ControlledRoundStats::passRate).toArray();
        double[] qual = list.stream().mapToDouble(ControlledRoundStats::avgQualityScore).toArray();
        double[] lat = list.stream().mapToDouble(ControlledRoundStats::avgLatencyMs).toArray();
        double[] tTok = list.stream().mapToDouble(ControlledRoundStats::targetTokens).toArray();
        double[] jTok = list.stream().mapToDouble(ControlledRoundStats::judgeTokens).toArray();
        double[] allTok = list.stream().mapToDouble(ControlledRoundStats::totalTokens).toArray();
        double[] tCost = list.stream().mapToDouble(r -> r.targetCostUsd().doubleValue()).toArray();
        double[] jCost = list.stream().mapToDouble(r -> r.judgeCostUsd().doubleValue()).toArray();
        double[] allCost = list.stream().mapToDouble(r -> r.totalCostUsd().doubleValue()).toArray();

        String judgeCol = "—";
        if (list.get(0).judgePassRate() != null) {
            double[] jp = list.stream().mapToDouble(ControlledRoundStats::judgePassRate).toArray();
            double[] ja = list.stream().mapToDouble(ControlledRoundStats::judgeAvgScore).toArray();
            judgeCol = String.format(Locale.ROOT, "%.4f / %.4f ± %.4f", mean(jp), mean(ja), stddev(ja));
        }
        md.append(String.format(Locale.ROOT,
                "| %s | %d | %.4f ± %.4f | %.4f ± %.4f | %s | %.1f ± %.1f | %.0f | %.0f | %.0f | %.6f | %.6f | %.6f | `%s` |\n",
                label, list.size(),
                mean(pass), stddev(pass),
                mean(qual), stddev(qual),
                judgeCol,
                mean(lat), stddev(lat),
                mean(tTok), mean(jTok), mean(allTok),
                mean(tCost), mean(jCost), mean(allCost),
                list.get(0).costAccountingStatus()));
    }

    private static String envOrDefault(String key, String fallback) {
        String v = System.getenv(key);
        return (v == null || v.isBlank()) ? fallback : v.trim();
    }

    private static double mean(double[] arr) {
        double sum = 0.0;
        for (double v : arr) sum += v;
        return sum / Math.max(1, arr.length);
    }

    private static double stddev(double[] arr) {
        double m = mean(arr);
        double s = 0.0;
        for (double v : arr) {
            double d = v - m;
            s += d * d;
        }
        return Math.sqrt(s / Math.max(1, arr.length));
    }

    static String loginAsAdmin(MockMvc mockMvc, ObjectMapper objectMapper) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    static long createOpenAiProvider(
            MockMvc mockMvc, ObjectMapper objectMapper, String token,
            String name, String baseUrl, String apiKey, String model, String pricingJson) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("providerType", "OPENAI_COMPATIBLE");
        body.put("baseUrl", baseUrl);
        body.put("apiKey", apiKey);
        body.put("defaultModel", model);
        body.put("pricingJson", pricingJson);
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private static Map<String, Object> buildPromptRunBody(
            String name, long datasetId, int versionNo, long providerId,
            int concurrency, double rateLimitPerSec, int rateLimitBurst, long timeoutMs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("userPromptTemplate", BARE_USER_PROMPT_TEMPLATE);
        body.put("concurrency", concurrency);
        body.put("maxAttempts", 3);
        body.put("requestTimeoutMs", timeoutMs);
        body.put("rateLimitPerSec", rateLimitPerSec);
        body.put("rateLimitBurst", rateLimitBurst);
        body.put("ruleEvalEnabled", true);
        body.put("llmJudgeEnabled", false);
        return body;
    }

    private static Map<String, Object> buildRagRunBody(
            String name, long datasetId, int versionNo, long providerId, long corpusId,
            String mode, int topK, double alpha, boolean ruleEval, boolean judgeEval,
            int concurrency, double rateLimitPerSec, int rateLimitBurst, long timeoutMs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "RAG");
        body.put("providerId", providerId);
        body.put("ragCorpusId", corpusId);
        body.put("ragRetrievalMode", mode);
        body.put("ragTopK", topK);
        body.put("ragHybridAlpha", alpha);
        body.put("concurrency", concurrency);
        body.put("maxAttempts", 3);
        body.put("requestTimeoutMs", timeoutMs);
        body.put("rateLimitPerSec", rateLimitPerSec);
        body.put("rateLimitBurst", rateLimitBurst);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval) {
            body.put("judgeProviderId", providerId);
            body.put("judgePassMinRawScore", 4);
        }
        return body;
    }

    private static long startAndAwaitRun(
            MockMvc mockMvc, ObjectMapper objectMapper, EvalRunService evalRunService,
            String token, Map<String, Object> body) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(evalRunService, runId, Duration.ofMinutes(5));
        return runId;
    }

    private static long startAndAwaitRescore(
            MockMvc mockMvc, ObjectMapper objectMapper, EvalRunService evalRunService,
            String token, long sourceRunId, String name, boolean ruleEval, boolean judgeEval, Long judgeProviderId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval && judgeProviderId != null) {
            body.put("judgeProviderId", judgeProviderId);
            body.put("judgePassMinRawScore", 4);
        }
        body.put("concurrency", 8);
        MvcResult res = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(evalRunService, runId, Duration.ofMinutes(2));
        return runId;
    }

    private static JsonNode createDiff(
            MockMvc mockMvc, ObjectMapper objectMapper, String token,
            String name, long baseRunId, long candidateRunId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "baseRunId", baseRunId,
                                "candidateRunId", candidateRunId))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }

    private static EvalRunDetailView awaitTerminal(EvalRunService evalRunService, Long runId, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            EvalRunDetailView detail = evalRunService.getRunDetail(runId);
            if (EvalRunStatus.valueOf(detail.status()).isTerminal()) {
                return detail;
            }
            Thread.sleep(50);
        }
        return evalRunService.getRunDetail(runId);
    }

    private static JsonNode getJson(MockMvc mockMvc, ObjectMapper objectMapper, String token, String path)
            throws Exception {
        MvcResult res = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
