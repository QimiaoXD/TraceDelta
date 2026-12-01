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
 * Live real-LLM empirical benchmark (E5: Real OpenAI-Compatible Model Supplement).
 *
 * <p>Requires {@code TRACEDELTA_LIVE_API_KEY} environment variable; automatically skipped when absent.
 * Never logs or writes any API key or credential to disk.
 *
 * <p>Run command:
 * {@code TRACEDELTA_LIVE_API_KEY=... mvn -f backend/pom.xml test -Pbenchmark-live -Dbenchmark.writeReport=true}
 */
@Tag("benchmark-live")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RealLlmExperimentTest {

    private static final boolean WRITE_DOCS_REPORT =
            Boolean.parseBoolean(System.getProperty("benchmark.writeReport", "false"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRunService evalRunService;

    @Test
    void runsRealLlmBareVsRagThreeRoundsWithLlmJudgeAndL2Rescore() throws Exception {
        String apiKey = System.getenv("TRACEDELTA_LIVE_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(),
                "TRACEDELTA_LIVE_API_KEY not provided; skipping live LLM benchmark");

        String baseUrl = envOrDefault("TRACEDELTA_LIVE_BASE_URL", "https://api.deepseek.com/v1");
        String model = envOrDefault("TRACEDELTA_LIVE_MODEL", "deepseek-chat");
        int rounds = Integer.parseInt(envOrDefault("TRACEDELTA_LIVE_ROUNDS", "3"));
        String pricingJson = "{\"inputPer1k\":0.00028,\"outputPer1k\":0.00042}";

        String token = loginAsAdmin();

        // 1. Bootstrap built-in 24-doc Chinese corpus + 20-case gold dataset
        MvcResult bootRes = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode boot = objectMapper.readTree(bootRes.getResponse().getContentAsString()).path("data");
        long corpusId = boot.path("corpus").path("id").asLong();
        long datasetId = boot.path("datasetId").asLong();

        // 2. Create real OpenAI-compatible provider (encrypted in memory H2 DB, never logged)
        long providerId = createOpenAiProvider(token, "live-" + model, baseUrl, apiKey, model, pricingJson);

        // 3. Baseline: Bare PROMPT (no RAG context), 1 round, rule evaluation enabled
        long bareStartNs = System.nanoTime();
        long bareRunId = startAndAwaitRun(token, buildPromptRunBody(
                "live-bare-" + model, datasetId, 1, providerId, true, false, null));
        double bareWallSec = (System.nanoTime() - bareStartNs) / 1_000_000_000.0;
        JsonNode bareDetail = getJson(token, "/api/runs/" + bareRunId);
        JsonNode bareBreakdown = getJson(token, "/api/runs/" + bareRunId + "/score-breakdown");

        // 4. Treatment: RAG (HYBRID, topK=3) + Rule Eval + LLM-as-a-Judge (same provider, shared bucket) x N rounds
        record RoundMetrics(
                int round,
                long runId,
                double wallSec,
                int succeeded,
                int failed,
                double passRate,
                double avgQualityScore,
                double judgePassRate,
                double judgeAvgScore,
                double hitAt3,
                double recallAt3,
                double mrr,
                long avgLatencyMs,
                long p95LatencyMs,
                long totalTokens,
                BigDecimal totalCostUsd) {}

        List<RoundMetrics> ragRounds = new ArrayList<>();
        for (int r = 1; r <= rounds; r++) {
            long startNs = System.nanoTime();
            long runId = startAndAwaitRun(token, buildRagRunBody(
                    "live-rag-hybrid-r" + r, datasetId, 1, providerId, corpusId, "HYBRID", 3, 0.5, true, true));
            double wallSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
            JsonNode detail = getJson(token, "/api/runs/" + runId);
            JsonNode breakdown = getJson(token, "/api/runs/" + runId + "/score-breakdown");
            JsonNode ragMetrics = getJson(token, "/api/runs/" + runId + "/rag-metrics");

            double judgePassRate = 0.0;
            double judgeAvgScore = 0.0;
            long judgeTotal = 0L;
            for (JsonNode item : breakdown) {
                if ("llm_judge".equals(item.path("evaluatorType").asText())) {
                    judgeTotal = item.path("totalCount").asLong();
                    judgePassRate = item.path("passRate").asDouble();
                    judgeAvgScore = item.path("avgScore").asDouble();
                }
            }
            assertThat(judgeTotal).isEqualTo(20L);

            ragRounds.add(new RoundMetrics(
                    r,
                    runId,
                    wallSec,
                    detail.path("succeededCases").asInt(),
                    detail.path("failedCases").asInt(),
                    detail.path("passRate").asDouble(),
                    detail.path("avgQualityScore").asDouble(),
                    judgePassRate,
                    judgeAvgScore,
                    ragMetrics.path("hitRateAtK").asDouble(),
                    ragMetrics.path("avgRecallAtK").asDouble(),
                    ragMetrics.path("mrr").asDouble(),
                    detail.path("avgLatencyMs").asLong(),
                    detail.path("p95LatencyMs").asLong(),
                    detail.path("totalInputTokens").asLong() + detail.path("totalOutputTokens").asLong(),
                    new BigDecimal(detail.path("totalCostUsd").asText("0"))));
        }

        // 5. 5D Regression Diff: Bare PROMPT vs RAG Round 1
        long firstRagRunId = ragRounds.get(0).runId();
        JsonNode diff = createDiff(token, bareRunId, firstRagRunId);

        // 6. L2 Offline RESCORE on RAG Round 1 (rule-only rescore -> zero target API calls, $0.00 cost)
        long rescoreStartNs = System.nanoTime();
        long rescoreRunId = startAndAwaitRescore(token, firstRagRunId);
        double rescoreWallSec = (System.nanoTime() - rescoreStartNs) / 1_000_000_000.0;
        JsonNode rescoreDetail = getJson(token, "/api/runs/" + rescoreRunId);

        assertThat(bareDetail.path("succeededCases").asInt()).isGreaterThan(0);
        assertThat(ragRounds).allSatisfy(rm -> assertThat(rm.succeeded()).isGreaterThan(0));
        assertThat(rescoreDetail.path("runType").asText()).isEqualTo("RESCORE");
        assertThat(rescoreDetail.path("totalInputTokens").asLong()).isEqualTo(0L);
        assertThat(rescoreDetail.path("totalOutputTokens").asLong()).isEqualTo(0L);
        assertThat(new BigDecimal(rescoreDetail.path("totalCostUsd").asText("0"))).isEqualByComparingTo(BigDecimal.ZERO);

        // Compute multi-round mean & stddev
        double[] passRates = ragRounds.stream().mapToDouble(RoundMetrics::passRate).toArray();
        double[] qualityScores = ragRounds.stream().mapToDouble(RoundMetrics::avgQualityScore).toArray();
        double[] judgePassRates = ragRounds.stream().mapToDouble(RoundMetrics::judgePassRate).toArray();
        double[] judgeAvgScores = ragRounds.stream().mapToDouble(RoundMetrics::judgeAvgScore).toArray();
        double[] avgLatencies = ragRounds.stream().mapToDouble(RoundMetrics::avgLatencyMs).toArray();
        double[] p95Latencies = ragRounds.stream().mapToDouble(RoundMetrics::p95LatencyMs).toArray();
        double[] totalTokensArr = ragRounds.stream().mapToDouble(RoundMetrics::totalTokens).toArray();
        double[] wallSecs = ragRounds.stream().mapToDouble(RoundMetrics::wallSec).toArray();

        StringBuilder md = new StringBuilder();
        md.append("# TraceDelta 真实大模型补充实测报告（E5：").append(model).append("）\n\n");
        md.append("- 采集时间：`").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("`\n");
        md.append("- 被测/裁判模型：`").append(model).append("`（OpenAI 兼容接口：`").append(baseUrl).append("`）\n");
        md.append("- 评测数据：内置 24 篇中文技术语料 × 20 题测试集（`builtin-zh-rag-dataset.jsonl`）\n");
        md.append("- 并发/限流配置：`concurrency = 6`，`rateLimitPerSec = 5.0`，`rateLimitBurst = 6`，`maxAttempts = 3`（生成与 LLM-as-a-Judge 共享同一渠道令牌桶）\n");
        md.append("- 费用估算口径：`inputPer1k = $0.00028`，`outputPer1k = $0.00042`（按 Provider 配置单价自动核算，仅供参考）\n");
        md.append("- JVM / OS：`").append(System.getProperty("java.vm.name")).append(" ")
                .append(System.getProperty("java.version")).append("` / `")
                .append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.arch")).append("`\n\n");

        md.append("## 1. 裸答（PROMPT）vs 混合检索 RAG + LLM-as-a-Judge（3 轮重复测量）\n\n");
        md.append("| 实验组 | 成功/失败 | 综合通过率 | 平均质量分 | Judge 通过率 | Judge 均分 | Hit@3 / Recall@3 / MRR | 平均延迟 (ms) | P95 延迟 (ms) | 总 Tokens | 估算费用 ($) | 端到端耗时 (s) |\n");
        md.append("|---|---|---:|---:|---:|---:|---|---:|---:|---:|---:|---:|\n");

        long bareTokens = bareDetail.path("totalInputTokens").asLong() + bareDetail.path("totalOutputTokens").asLong();
        md.append(String.format(Locale.ROOT,
                "| Bare PROMPT（无检索基线） | %d / %d | %.4f | %.4f | — | — | — | %d | %d | %d | %s | %.2f |\n",
                bareDetail.path("succeededCases").asInt(),
                bareDetail.path("failedCases").asInt(),
                bareDetail.path("passRate").asDouble(),
                bareDetail.path("avgQualityScore").asDouble(),
                bareDetail.path("avgLatencyMs").asLong(),
                bareDetail.path("p95LatencyMs").asLong(),
                bareTokens,
                bareDetail.path("totalCostUsd").asText("0"),
                bareWallSec));

        for (RoundMetrics rm : ragRounds) {
            md.append(String.format(Locale.ROOT,
                    "| RAG HYBRID + Judge（第 %d 轮） | %d / %d | %.4f | %.4f | %.4f | %.4f | %.2f / %.2f / %.2f | %d | %d | %d | %s | %.2f |\n",
                    rm.round(), rm.succeeded(), rm.failed(), rm.passRate(), rm.avgQualityScore(),
                    rm.judgePassRate(), rm.judgeAvgScore(), rm.hitAt3(), rm.recallAt3(), rm.mrr(),
                    rm.avgLatencyMs(), rm.p95LatencyMs(), rm.totalTokens(), rm.totalCostUsd().toPlainString(), rm.wallSec()));
        }

        md.append(String.format(Locale.ROOT,
                "| **RAG HYBRID + Judge（%d 轮均值 ± 标准差）** | — | **%.4f ± %.4f** | **%.4f ± %.4f** | **%.4f ± %.4f** | **%.4f ± %.4f** | **%.2f / %.2f / %.2f** | **%.1f ± %.1f** | **%.1f ± %.1f** | **%.0f ± %.0f** | — | **%.2f ± %.2f** |\n\n",
                rounds,
                mean(passRates), stddev(passRates),
                mean(qualityScores), stddev(qualityScores),
                mean(judgePassRates), stddev(judgePassRates),
                mean(judgeAvgScores), stddev(judgeAvgScores),
                ragRounds.get(0).hitAt3(), ragRounds.get(0).recallAt3(), ragRounds.get(0).mrr(),
                mean(avgLatencies), stddev(avgLatencies),
                mean(p95Latencies), stddev(p95Latencies),
                mean(totalTokensArr), stddev(totalTokensArr),
                mean(wallSecs), stddev(wallSecs)));

        md.append("## 2. 裸答 vs RAG（第 1 轮）五维 Regression Diff 摘要\n\n");
        md.append("| 指标 | 基准（裸答 PROMPT） | 候选（RAG HYBRID + Judge） | 变化量 |\n");
        md.append("|---|---:|---:|---:|\n");
        md.append(String.format(Locale.ROOT, "| 通过率 | %.4f | %.4f | %+.4f |\n",
                diff.path("basePassRate").asDouble(), diff.path("candidatePassRate").asDouble(),
                diff.path("passRateDelta").asDouble()));
        md.append(String.format(Locale.ROOT, "| 平均质量分 | %.4f | %.4f | %+.4f |\n",
                diff.path("baseAvgQualityScore").asDouble(), diff.path("candidateAvgQualityScore").asDouble(),
                diff.path("avgQualityScoreDelta").asDouble()));
        md.append(String.format(Locale.ROOT, "| 总 Tokens | %d | %d | %+d |\n",
                diff.path("baseTotalTokens").asLong(), diff.path("candidateTotalTokens").asLong(),
                diff.path("candidateTotalTokens").asLong() - diff.path("baseTotalTokens").asLong()));
        md.append(String.format(Locale.ROOT, "| 五维退化统计 | — | — | `F=%d Q=%d P=%d C=%d R=%d` |\n\n",
                diff.path("functionalRegressions").asInt(),
                diff.path("qualityRegressions").asInt(),
                diff.path("performanceRegressions").asInt(),
                diff.path("costRegressions").asInt(),
                diff.path("reliabilityRegressions").asInt()));

        md.append("## 3. L2 离线重评（`RESCORE`）真实成本与耗时对照\n\n");
        md.append("对 RAG 第 1 轮历史输出执行 L2 离线重评（仅重新运行规则断言，不重调被测模型）：\n\n");
        md.append("| 任务类型 | 目标模型调用次数 | 规则评分通过率 | 平均质量分 | 消耗 Tokens | 估算费用 ($) | 耗时 (s) |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        md.append(String.format(Locale.ROOT, "| 原始在线评测（`STANDARD`） | 20（+20 Judge） | %.4f | %.4f | %d | %s | %.2f |\n",
                ragRounds.get(0).passRate(), ragRounds.get(0).avgQualityScore(),
                ragRounds.get(0).totalTokens(), ragRounds.get(0).totalCostUsd().toPlainString(),
                ragRounds.get(0).wallSec()));
        md.append(String.format(Locale.ROOT, "| L2 离线重评（`RESCORE`） | **0** | %.4f | %.4f | **0** | **$0** | **%.3f** |\n",
                rescoreDetail.path("passRate").asDouble(), rescoreDetail.path("avgQualityScore").asDouble(),
                rescoreWallSec));

        String report = md.toString();
        System.out.println("\n==================== TRACEDELTA LIVE LLM REPORT ====================");
        System.out.println(report);
        System.out.println("====================================================================\n");

        Path targetReport = Path.of("target", "benchmark-results", "e5-deepseek-live-latest.md");
        Files.createDirectories(targetReport.getParent());
        Files.writeString(targetReport, report, StandardCharsets.UTF_8);

        if (WRITE_DOCS_REPORT) {
            Path docsReport = Path.of("..", "docs", "experiments", "results", "e5-deepseek-live-latest.md").normalize();
            Files.createDirectories(docsReport.getParent());
            Files.writeString(docsReport, report, StandardCharsets.UTF_8);
        }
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

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private long createOpenAiProvider(
            String token, String name, String baseUrl, String apiKey, String model, String pricingJson)
            throws Exception {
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

    private Map<String, Object> buildPromptRunBody(
            String name, long datasetId, int versionNo, long providerId,
            boolean ruleEval, boolean judgeEval, Long judgeProviderId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("promptTemplate", "请用简洁准确的中文回答以下软件工程问题：\n{{question}}");
        body.put("concurrency", 6);
        body.put("maxAttempts", 3);
        body.put("requestTimeoutMs", 45_000L);
        body.put("rateLimitPerSec", 5.0);
        body.put("rateLimitBurst", 6);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval && judgeProviderId != null) {
            body.put("judgeProviderId", judgeProviderId);
            body.put("judgePassMinRawScore", 4);
        }
        return body;
    }

    private Map<String, Object> buildRagRunBody(
            String name, long datasetId, int versionNo, long providerId, long corpusId,
            String mode, int topK, double alpha, boolean ruleEval, boolean judgeEval) {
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
        body.put("concurrency", 6);
        body.put("maxAttempts", 3);
        body.put("requestTimeoutMs", 45_000L);
        body.put("rateLimitPerSec", 5.0);
        body.put("rateLimitBurst", 6);
        body.put("ruleEvalEnabled", ruleEval);
        body.put("llmJudgeEnabled", judgeEval);
        if (judgeEval) {
            body.put("judgeProviderId", providerId);
            body.put("judgePassMinRawScore", 4);
        }
        return body;
    }

    private long startAndAwaitRun(String token, Map<String, Object> body) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(runId, Duration.ofMinutes(5));
        return runId;
    }

    private long startAndAwaitRescore(String token, long sourceRunId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "live-l2-rescore-rule-only");
        body.put("ruleEvalEnabled", true);
        body.put("llmJudgeEnabled", false);
        body.put("concurrency", 8);
        MvcResult res = mockMvc.perform(post("/api/runs/" + sourceRunId + "/rescore")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(runId, Duration.ofMinutes(1));
        return runId;
    }

    private JsonNode createDiff(String token, long baseRunId, long candidateRunId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "DeepSeek Bare vs RAG Hybrid");
        body.put("baseRunId", baseRunId);
        body.put("candidateRunId", candidateRunId);
        MvcResult res = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }

    private EvalRunDetailView awaitTerminal(Long runId, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            EvalRunDetailView detail = evalRunService.getRunDetail(runId);
            if (EvalRunStatus.valueOf(detail.status()).isTerminal()) {
                return detail;
            }
            Thread.sleep(200);
        }
        return evalRunService.getRunDetail(runId);
    }

    private JsonNode getJson(String token, String path) throws Exception {
        MvcResult res = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
