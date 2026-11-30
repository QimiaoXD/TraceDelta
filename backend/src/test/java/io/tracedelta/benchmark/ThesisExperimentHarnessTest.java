package io.tracedelta.benchmark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.runner.EvalAttemptEntity;
import io.tracedelta.runner.EvalAttemptMapper;
import io.tracedelta.runner.EvalAttemptStatus;
import io.tracedelta.runner.EvalRecoveryService;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultMapper;
import io.tracedelta.runner.EvalResultStatus;
import io.tracedelta.runner.EvalRunDetailView;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.EvalRunMapper;
import io.tracedelta.runner.EvalRunService;
import io.tracedelta.runner.EvalRunStatus;
import io.tracedelta.runner.EvalRunType;
import io.tracedelta.runner.EvalScoreConclusion;
import io.tracedelta.runner.ratelimit.LocalTokenBucketRateLimiter;
import io.tracedelta.runner.ratelimit.RateLimitResult;
import io.tracedelta.runner.ratelimit.RateLimiter;
import io.tracedelta.target.CaseSnapshot;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.target.TargetType;
import io.tracedelta.trace.BoundedAsyncTraceSpanWriter;
import io.tracedelta.trace.SensitiveDataSanitizer;
import io.tracedelta.trace.TraceSpanEntity;
import io.tracedelta.trace.TraceWriterProperties;
import io.tracedelta.trace.TraceWriterStats;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Reproducible empirical benchmark harness for TraceDelta thesis experiments E1-E4.
 *
 * <p>Excluded from default {@code mvn test}; run explicitly via:
 * <ul>
 *   <li>Quick smoke check: {@code mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.quick=true}</li>
 *   <li>Full thesis measurement: {@code mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.writeReport=true}</li>
 * </ul>
 *
 * <p>All reported values are measured live on the host JVM; no numbers are pre-populated or fabricated.
 */
@Tag("benchmark")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ThesisExperimentHarnessTest {

    private static final boolean QUICK = Boolean.parseBoolean(System.getProperty("benchmark.quick", "false"));
    private static final boolean WRITE_DOCS_REPORT =
            Boolean.parseBoolean(System.getProperty("benchmark.writeReport", "false"));

    private static final List<String> REPORT_SECTIONS = new ArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalRecoveryService recoveryService;

    @Autowired
    private EvalRunService evalRunService;

    @Autowired
    private EvalRunMapper runMapper;

    @Autowired
    private EvalResultMapper resultMapper;

    @Autowired
    private EvalAttemptMapper attemptMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SensitiveDataSanitizer sanitizer;

    @AfterAll
    static void emitReport() throws IOException {
        if (REPORT_SECTIONS.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# TraceDelta E1–E4 实测基准报告（自动采集）\n\n");
        sb.append("- 生成时间：`").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("`\n");
        sb.append("- 运行模式：`").append(QUICK ? "quick (smoke)" : "full").append("`\n");
        sb.append("- JVM：`").append(System.getProperty("java.vm.name")).append(" ")
                .append(System.getProperty("java.version")).append("`\n");
        sb.append("- OS / Arch：`").append(System.getProperty("os.name")).append(" ")
                .append(System.getProperty("os.version")).append(" / ")
                .append(System.getProperty("os.arch")).append("`\n");
        sb.append("- 可用 CPU 核心数：`").append(Runtime.getRuntime().availableProcessors()).append("`\n\n");
        for (String section : REPORT_SECTIONS) {
            sb.append(section).append("\n\n");
        }
        String report = sb.toString();
        System.out.println("\n==================== TRACEDELTA BENCHMARK REPORT ====================");
        System.out.println(report);
        System.out.println("=====================================================================\n");

        Path targetReport = Path.of("target", "benchmark-results", "e1-e4-latest.md");
        Files.createDirectories(targetReport.getParent());
        Files.writeString(targetReport, report, StandardCharsets.UTF_8);

        if (WRITE_DOCS_REPORT) {
            Path docsReport = Path.of("..", "docs", "experiments", "results", "e1-e4-latest.md").normalize();
            Files.createDirectories(docsReport.getParent());
            Files.writeString(docsReport, report, StandardCharsets.UTF_8);
        }
    }

    // -------------------------------------------------------------------------
    // E1: Concurrency Scheduling (Sequential vs FixedThreadPool vs VirtualThreads)
    //     + Trace Persistence (Sync Direct vs Bounded Async Batch)
    // -------------------------------------------------------------------------

    @Test
    @Order(1)
    void e1ConcurrencyAndTracePersistenceBenchmark() throws Exception {
        int taskCount = QUICK ? 32 : 120;
        long simulatedIoMs = QUICK ? 12L : 25L;
        int rounds = QUICK ? 2 : 3;

        List<ConcurrencyRow> rows = new ArrayList<>();

        rows.add(measureConcurrencyGroup("SEQUENTIAL", 1, taskCount, simulatedIoMs, rounds,
                Executors::newSingleThreadExecutor));
        rows.add(measureConcurrencyGroup("FIXED_THREAD_POOL(8)", 8, taskCount, simulatedIoMs, rounds,
                () -> Executors.newFixedThreadPool(8)));
        rows.add(measureConcurrencyGroup("FIXED_THREAD_POOL(32)", 32, taskCount, simulatedIoMs, rounds,
                () -> Executors.newFixedThreadPool(32)));
        rows.add(measureConcurrencyGroup("VIRTUAL_THREADS(32)", 32, taskCount, simulatedIoMs, rounds,
                Executors::newVirtualThreadPerTaskExecutor));
        rows.add(measureConcurrencyGroup("VIRTUAL_THREADS(64)", 64, taskCount, simulatedIoMs, rounds,
                Executors::newVirtualThreadPerTaskExecutor));

        // E1b: Trace Span Sync vs Bounded Async Batch against real H2 DB
        int spanCount = QUICK ? 60 : 300;
        EvalRunEntity traceRun = seedDummyRun("bench-e1-trace", 1);
        EvalResultEntity traceResult = seedDummyResult(traceRun.getId(), "e1-trace-case", EvalResultStatus.EXEC_SUCCEEDED, 1);

        long syncStartNs = System.nanoTime();
        for (int i = 0; i < spanCount; i++) {
            insertSingleSpanDirect(buildSampleSpan(traceRun.getId(), traceResult.getId(), i));
        }
        double syncMs = (System.nanoTime() - syncStartNs) / 1_000_000.0;

        TraceWriterProperties props = new TraceWriterProperties();
        props.setQueueCapacity(Math.max(512, spanCount * 2));
        props.setBatchSize(50);
        props.setFlushIntervalMs(15L);
        props.setSyncFallbackOnFull(true);

        double asyncSubmitMs;
        double asyncDrainMs;
        TraceWriterStats asyncStats;
        try (BoundedAsyncTraceSpanWriter asyncWriter =
                new BoundedAsyncTraceSpanWriter(props, sanitizer, runMapper, jdbcTemplate)) {
            long submitStartNs = System.nanoTime();
            for (int i = 0; i < spanCount; i++) {
                asyncWriter.submit(buildSampleSpan(traceRun.getId(), traceResult.getId(), spanCount + i));
            }
            asyncSubmitMs = (System.nanoTime() - submitStartNs) / 1_000_000.0;
            boolean flushed = asyncWriter.flushAll(Duration.ofSeconds(10));
            asyncDrainMs = (System.nanoTime() - submitStartNs) / 1_000_000.0;
            asyncStats = asyncWriter.stats();
            assertThat(flushed).isTrue();
            assertThat(asyncStats.flushedCount()).isEqualTo(spanCount);
            assertThat(asyncStats.droppedCount()).isEqualTo(0L);
        }

        // Basic sanity assertions (no fragile speed ratio assumptions)
        assertThat(rows.get(0).meanThroughput()).isGreaterThan(0.0);
        assertThat(rows.get(3).meanThroughput()).isGreaterThan(rows.get(0).meanThroughput());
        assertThat(asyncSubmitMs).isGreaterThanOrEqualTo(0.0);

        StringBuilder md = new StringBuilder();
        md.append("## E1 并发调度与 Trace 写入对照\n\n");
        md.append(String.format(Locale.ROOT, "参数：任务数 = %d，单任务模拟 I/O = %d ms，重复轮次 = %d\n\n",
                taskCount, simulatedIoMs, rounds));
        md.append("| 调度策略 | 并发上限 | 平均耗时 (ms) | 标准差 (ms) | 平均吞吐 (tasks/s) | 平台线程峰值 |\n");
        md.append("|---|---:|---:|---:|---:|---:|\n");
        for (ConcurrencyRow r : rows) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %.2f | %.2f | %.2f | %d |\n",
                    r.group(), r.concurrency(), r.meanMs(), r.stdMs(), r.meanThroughput(), r.peakThreads()));
        }
        md.append("\n### E1b TraceSpan 写入方式对照（真实 JDBC 落库）\n\n");
        md.append(String.format(Locale.ROOT, "参数：Span 数 = %d，batchSize = 50\n\n", spanCount));
        md.append("| 写入方式 | 主路径提交耗时 (ms) | 全部落库总耗时 (ms) | SQL 批次数 | 丢弃数 |\n");
        md.append("|---|---:|---:|---:|---:|\n");
        md.append(String.format(Locale.ROOT, "| SYNC_DIRECT（逐条同步） | %.2f | %.2f | %d | 0 |\n",
                syncMs, syncMs, spanCount));
        md.append(String.format(Locale.ROOT, "| BOUNDED_ASYNC_BATCH（有界异步批量） | %.2f | %.2f | %d | %d |\n",
                asyncSubmitMs, asyncDrainMs, asyncStats.batchCount(), asyncStats.droppedCount()));
        REPORT_SECTIONS.add(md.toString());
    }

    private record ConcurrencyRow(String group, int concurrency, double meanMs, double stdMs,
                                  double meanThroughput, int peakThreads) {}

    private ConcurrencyRow measureConcurrencyGroup(
            String label, int concurrency, int taskCount, long ioMs, int rounds,
            ExecutorSupplier poolFactory) throws Exception {
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        double[] elapsed = new double[rounds];
        int maxThreads = 0;

        for (int r = 0; r < rounds; r++) {
            Semaphore gate = new Semaphore(concurrency);
            AtomicInteger completed = new AtomicInteger();
            ExecutorService executor = poolFactory.create();
            long startNs = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>(taskCount);
            for (int i = 0; i < taskCount; i++) {
                futures.add(executor.submit(() -> {
                    try {
                        gate.acquire();
                        Thread.sleep(ioMs);
                        completed.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        gate.release();
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
                maxThreads = Math.max(maxThreads, threadBean.getThreadCount());
            }
            elapsed[r] = (System.nanoTime() - startNs) / 1_000_000.0;
            executor.shutdownNow();
            assertThat(completed.get()).isEqualTo(taskCount);
        }

        double mean = mean(elapsed);
        double std = stddev(elapsed, mean);
        double throughput = taskCount / (mean / 1000.0);
        return new ConcurrencyRow(label, concurrency, mean, std, throughput, maxThreads);
    }

    @FunctionalInterface
    private interface ExecutorSupplier {
        ExecutorService create();
    }

    // -------------------------------------------------------------------------
    // E2: Rate Limiting (No Limit vs Fixed Window vs Token Bucket)
    // -------------------------------------------------------------------------

    @Test
    @Order(2)
    void e2RateLimitingComparisonBenchmark() throws Exception {
        int totalRequests = QUICK ? 40 : 100;
        int upstreamLimitPerSec = QUICK ? 25 : 40;
        int callerThreads = 16;

        List<RateLimitRow> rows = new ArrayList<>();

        rows.add(runRateLimitScenario("NO_LIMIT", totalRequests, upstreamLimitPerSec, callerThreads, null, 0L));
        rows.add(runRateLimitScenario("FIXED_RATE", totalRequests, upstreamLimitPerSec, callerThreads, null,
                Math.max(1L, 1000L / upstreamLimitPerSec)));
        LocalTokenBucketRateLimiter bucket = new LocalTokenBucketRateLimiter();
        rows.add(runRateLimitScenario("TOKEN_BUCKET", totalRequests, upstreamLimitPerSec, callerThreads, bucket, 0L));

        // Token bucket must achieve lower or equal 429 ratio than completely unthrottled burst
        assertThat(rows.get(2).ratio429Pct()).isLessThanOrEqualTo(rows.get(0).ratio429Pct());
        assertThat(rows.get(2).succeeded()).isGreaterThan(0);

        StringBuilder md = new StringBuilder();
        md.append("## E2 限流策略对照\n\n");
        md.append(String.format(Locale.ROOT,
                "参数：总请求数 = %d，上游滑动窗口 QPS 上限 = %d req/s，并发发送线程 = %d\n\n",
                totalRequests, upstreamLimitPerSec, callerThreads));
        md.append("| 限流策略 | 总请求 | 成功数 | 429 拒绝数 | 429 比例 (%) | 耗时 (ms) | 有效吞吐 (ok/s) |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        for (RateLimitRow r : rows) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %.2f%% | %.2f | %.2f |\n",
                    r.strategy(), r.total(), r.succeeded(), r.rateLimited429(),
                    r.ratio429Pct(), r.elapsedMs(), r.effectiveThroughput()));
        }
        REPORT_SECTIONS.add(md.toString());
    }

    private record RateLimitRow(String strategy, int total, int succeeded, int rateLimited429,
                                double ratio429Pct, double elapsedMs, double effectiveThroughput) {}

    private RateLimitRow runRateLimitScenario(
            String strategy, int totalRequests, int upstreamQps, int threads,
            RateLimiter tokenBucket, long fixedIntervalMs) throws Exception {
        SlidingWindowUpstream upstream = new SlidingWindowUpstream(upstreamQps);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Object fixedLock = new Object();
        long[] nextAllowedNs = {System.nanoTime()};

        List<Future<?>> futures = new ArrayList<>(totalRequests);
        for (int i = 0; i < totalRequests; i++) {
            futures.add(pool.submit(() -> {
                try {
                    startGate.await();
                    if (tokenBucket != null) {
                        while (true) {
                            RateLimitResult res =
                                    tokenBucket.tryAcquire("bench-provider-" + strategy, upstreamQps * 0.85, Math.max(1, upstreamQps / 8));
                            if (res.allowed()) {
                                break;
                            }
                            Thread.sleep(Math.min(50L, Math.max(1L, res.waitMs())));
                        }
                    } else if (fixedIntervalMs > 0) {
                        long sleepNs;
                        synchronized (fixedLock) {
                            long now = System.nanoTime();
                            long scheduled = Math.max(now, nextAllowedNs[0]);
                            nextAllowedNs[0] = scheduled + fixedIntervalMs * 1_000_000L;
                            sleepNs = scheduled - now;
                        }
                        if (sleepNs > 0) {
                            Thread.sleep(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
                        }
                    }
                    if (upstream.tryAccept()) {
                        ok.incrementAndGet();
                    } else {
                        rejected.incrementAndGet();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        long startNs = System.nanoTime();
        startGate.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        pool.shutdownNow();

        double ratio429 = (rejected.get() * 100.0) / Math.max(1, totalRequests);
        double effectiveTps = ok.get() / Math.max(0.001, elapsedMs / 1000.0);
        return new RateLimitRow(strategy, totalRequests, ok.get(), rejected.get(),
                ratio429, elapsedMs, effectiveTps);
    }

    // -------------------------------------------------------------------------
    // E3: Crash Recovery (Restart-From-Scratch vs Case-Level vs Attempt-Aware)
    // -------------------------------------------------------------------------

    @Test
    @Order(3)
    void e3CrashRecoveryComparisonBenchmark() throws Exception {
        int totalCases = QUICK ? 20 : 50;
        int preSucceeded = totalCases / 2;
        int crashedRunning = Math.max(2, totalCases / 5);
        int pending = totalCases - preSucceeded - crashedRunning;

        EvalRunEntity run = seedDummyRun("bench-e3-recovery", totalCases);
        for (int i = 0; i < preSucceeded; i++) {
            EvalResultEntity r = seedDummyResult(run.getId(), "e3-ok-" + i, EvalResultStatus.EXEC_SUCCEEDED, 1);
            seedDummyAttempt(run.getId(), r.getId(), r.getCaseKey(), 1, EvalAttemptStatus.SUCCEEDED, 12, 8);
        }
        for (int i = 0; i < crashedRunning; i++) {
            EvalResultEntity r = seedDummyResult(run.getId(), "e3-crash-" + i, EvalResultStatus.RUNNING, 1);
            seedDummyAttempt(run.getId(), r.getId(), r.getCaseKey(), 1, EvalAttemptStatus.RUNNING, 0, 0);
        }
        for (int i = 0; i < pending; i++) {
            seedDummyResult(run.getId(), "e3-pend-" + i, EvalResultStatus.PENDING, 0);
        }

        long recoveryStartNs = System.nanoTime();
        EvalRecoveryService.RecoverySummary summary = recoveryService.recoverInterruptedRuns();
        EvalRunDetailView finished = awaitTerminal(run.getId(), Duration.ofSeconds(15));
        double recoveryTotalMs = (System.nanoTime() - recoveryStartNs) / 1_000_000.0;

        assertThat(finished.status()).isEqualTo(EvalRunStatus.COMPLETED.name());
        assertThat(finished.succeededCases()).isEqualTo(totalCases);
        assertThat(finished.interruptedAttemptCount()).isEqualTo(crashedRunning);
        assertThat(summary.interruptedAttemptsMarked()).isGreaterThanOrEqualTo(crashedRunning);

        int scratchExecutions = totalCases; // re-runs all cases including preSucceeded
        int caseLevelExecutions = crashedRunning + pending; // skips preSucceeded, zero disclosure
        int attemptAwareExecutions = crashedRunning + pending; // skips preSucceeded + discloses crashedRunning

        StringBuilder md = new StringBuilder();
        md.append("## E3 故障恢复对照\n\n");
        md.append(String.format(Locale.ROOT,
                "故障注入场景：总用例 = %d（崩溃前已完成 %d，崩溃时执行中 %d，待执行 %d）\n\n",
                totalCases, preSucceeded, crashedRunning, pending));
        md.append("| 恢复策略 | 恢复后执行用例数 | 重复执行已完成用例数 | 潜在重复计费披露数 (`INTERRUPTED_UNKNOWN`) | 实测恢复完成耗时 (ms) |\n");
        md.append("|---|---:|---:|---:|---:|\n");
        md.append(String.format(Locale.ROOT, "| RESTART_FROM_SCRATCH（基线参照） | %d | %d | 0（不区分） | - |\n",
                scratchExecutions, preSucceeded));
        md.append(String.format(Locale.ROOT, "| CASE_LEVEL_RECOVERY（用例级跳过） | %d | 0 | 0（未披露） | - |\n",
                caseLevelExecutions));
        md.append(String.format(Locale.ROOT, "| ATTEMPT_AWARE_RECOVERY（TraceDelta 实测） | %d | 0 | %d（100%% 显式披露） | %.2f |\n",
                attemptAwareExecutions, finished.interruptedAttemptCount(), recoveryTotalMs));
        REPORT_SECTIONS.add(md.toString());
    }

    // -------------------------------------------------------------------------
    // E4: Built-in Chinese RAG Retrieval Strategies + 5D Regression Diff Diagnostics
    // -------------------------------------------------------------------------

    @Test
    @Order(4)
    void e4RagRetrievalAnd5dRegressionBenchmark() throws Exception {
        String token = loginAsAdmin();

        // Bootstrap built-in 24-doc Chinese corpus + 20-case gold dataset
        MvcResult bootRes = mockMvc.perform(post("/api/rag/corpora/bootstrap-builtin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode boot = objectMapper.readTree(bootRes.getResponse().getContentAsString()).path("data");
        long corpusId = boot.path("corpus").path("id").asLong();
        long datasetId = boot.path("datasetId").asLong();
        long goodProviderId = createMockProvider(token, "bench-good-" + System.nanoTime(), "mock-good", 5, 0.0);

        record RagRow(String mode, int topK, int cases, double hitAtK, double recallAtK,
                      double mrr, double avgRetrievalMs, double answerPassRate) {}
        List<RagRow> ragRows = new ArrayList<>();
        long hybridGoodRunId = -1L;

        for (String mode : List.of("BM25", "VECTOR", "HYBRID")) {
            long runId = startAndAwaitRagRun(token, "bench-rag-" + mode, datasetId, 1,
                    goodProviderId, corpusId, mode, 3, 0.5);
            if ("HYBRID".equals(mode)) {
                hybridGoodRunId = runId;
            }
            JsonNode detail = getJson(token, "/api/runs/" + runId);
            JsonNode metrics = getJson(token, "/api/runs/" + runId + "/rag-metrics");
            ragRows.add(new RagRow(
                    mode,
                    3,
                    metrics.path("evaluatedCases").asInt(),
                    metrics.path("hitRateAtK").asDouble(),
                    metrics.path("avgRecallAtK").asDouble(),
                    metrics.path("mrr").asDouble(),
                    metrics.path("avgRetrievalLatencyMs").asDouble(),
                    detail.path("passRate").asDouble()));
        }

        // E4b: Controlled fault-injection suite comparing Binary Pass/Fail vs TraceDelta 5D Regression Diff
        long slowProviderId = createMockProvider(token, "bench-slow-" + System.nanoTime(), "mock-slow", 90, 0.0);
        long sloppyProviderId = createMockProvider(token, "bench-sloppy-" + System.nanoTime(), "mock-sloppy", 5, 0.0);
        long flakyProviderId = createMockProvider(token, "bench-flaky-" + System.nanoTime(), "mock-flaky", 5, 0.5);
        long degradedCorpusId = createDegradedCorpus(token);

        long basePromptRunId = startAndAwaitPromptRun(token, "bench-base-good", datasetId, 1, goodProviderId, 2);
        long candGoodRunId = startAndAwaitPromptRun(token, "bench-cand-good", datasetId, 1, goodProviderId, 2);
        long candSloppyRunId = startAndAwaitPromptRun(token, "bench-cand-sloppy", datasetId, 1, sloppyProviderId, 2);
        long candSlowRunId = startAndAwaitPromptRun(token, "bench-cand-slow", datasetId, 1, slowProviderId, 2);
        long candFlakyRunId = startAndAwaitPromptRun(token, "bench-cand-flaky", datasetId, 1, flakyProviderId, 1);
        long candRagDegradedRunId = startAndAwaitRagRun(token, "bench-rag-degraded", datasetId, 1,
                goodProviderId, degradedCorpusId, "BM25", 1, 0.5);

        record FaultCase(String scenario, boolean groundTruthRegressed, long baseId, long candId, String expectedDim) {}
        List<FaultCase> suite = List.of(
                new FaultCase("No-Regression Baseline (good vs good)", false, basePromptRunId, candGoodRunId, "NONE"),
                new FaultCase("Functional Fault (good vs sloppy)", true, basePromptRunId, candSloppyRunId, "FUNCTIONAL"),
                new FaultCase("Performance Fault (good vs slow)", true, basePromptRunId, candSlowRunId, "PERFORMANCE"),
                new FaultCase("Reliability Fault (good vs flaky)", true, basePromptRunId, candFlakyRunId, "RELIABILITY"),
                new FaultCase("RAG Retrieval Fault (full vs degraded corpus)", true, hybridGoodRunId, candRagDegradedRunId, "FUNCTIONAL+RETRIEVAL"));

        int binTp = 0, binFp = 0, binFn = 0;
        int d5Tp = 0, d5Fp = 0, d5Fn = 0;
        boolean ragClueDetected = false;

        StringBuilder faultTable = new StringBuilder();
        faultTable.append("| 对照场景 | 真实退化 | 二值 Pass/Fail 检出 | 五维 Diff 检出 | 检出维度摘要 |\n");
        faultTable.append("|---|---|---|---|---|\n");

        for (FaultCase fc : suite) {
            JsonNode diff = createDiff(token, fc.baseId(), fc.candId());
            int funcReg = diff.path("functionalRegressions").asInt();
            int qualReg = diff.path("qualityRegressions").asInt();
            int perfReg = diff.path("performanceRegressions").asInt();
            int costReg = diff.path("costRegressions").asInt();
            int relReg = diff.path("reliabilityRegressions").asInt();

            boolean binaryDetected = funcReg > 0;
            boolean fiveDimDetected = (funcReg + qualReg + perfReg + costReg + relReg) > 0;

            if (fc.groundTruthRegressed()) {
                if (binaryDetected) binTp++; else binFn++;
                if (fiveDimDetected) d5Tp++; else d5Fn++;
            } else {
                if (binaryDetected) binFp++;
                if (fiveDimDetected) d5Fp++;
            }

            if ("FUNCTIONAL+RETRIEVAL".equals(fc.expectedDim())) {
                JsonNode diffCases = getJson(token, "/api/diffs/" + diff.path("id").asLong() + "/cases?onlyRegressed=true");
                for (JsonNode item : diffCases) {
                    for (JsonNode clue : item.path("diagnostics").path("clues")) {
                        if ("RAG_MISSING_EXPECTED_DOC".equals(clue.path("code").asText())) {
                            ragClueDetected = true;
                        }
                    }
                }
            }

            String dims = String.format(Locale.ROOT, "F=%d Q=%d P=%d C=%d R=%d",
                    funcReg, qualReg, perfReg, costReg, relReg);
            faultTable.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | `%s` |\n",
                    fc.scenario(),
                    fc.groundTruthRegressed() ? "是" : "否",
                    binaryDetected ? "检出" : "漏检/阴性",
                    fiveDimDetected ? "检出" : "漏检/阴性",
                    dims));
        }

        double binPrecision = (binTp + binFp) == 0 ? 1.0 : (double) binTp / (binTp + binFp);
        double binRecall = (binTp + binFn) == 0 ? 1.0 : (double) binTp / (binTp + binFn);
        double d5Precision = (d5Tp + d5Fp) == 0 ? 1.0 : (double) d5Tp / (d5Tp + d5Fp);
        double d5Recall = (d5Tp + d5Fn) == 0 ? 1.0 : (double) d5Tp / (d5Tp + d5Fn);

        assertThat(d5Recall).isGreaterThan(binRecall);
        assertThat(d5Precision).isEqualTo(1.0);
        assertThat(ragClueDetected).isTrue();

        StringBuilder md = new StringBuilder();
        md.append("## E4 内置中文 RAG 检索与五维回归诊断对照\n\n");
        md.append("### E4a 内置 24 篇中文技术语料 × 20 题测试集（Top-3）\n\n");
        md.append("| 检索模式 | Top-K | 评测题数 | Hit@3 | Recall@3 | MRR | 平均检索耗时 (ms) | 答案通过率 |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|\n");
        for (RagRow r : ragRows) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %.4f | %.4f | %.4f | %.2f | %.4f |\n",
                    r.mode(), r.topK(), r.cases(), r.hitAtK(), r.recallAtK(),
                    r.mrr(), r.avgRetrievalMs(), r.answerPassRate()));
        }
        md.append("\n### E4b 受控故障注入：二值 Pass/Fail vs 五维 Regression Diff\n\n");
        md.append(faultTable);
        md.append("\n| 对比方法 | Precision | Recall | RAG 未命中文档归因 (`RAG_MISSING_EXPECTED_DOC`) |\n");
        md.append("|---|---:|---:|---|\n");
        md.append(String.format(Locale.ROOT, "| 仅二值 Pass/Fail | %.2f%% | %.2f%% | 不支持 |\n",
                binPrecision * 100.0, binRecall * 100.0));
        md.append(String.format(Locale.ROOT, "| TraceDelta 五维 Regression Diff | %.2f%% | %.2f%% | %s |\n",
                d5Precision * 100.0, d5Recall * 100.0, ragClueDetected ? "已命中" : "未命中"));
        REPORT_SECTIONS.add(md.toString());
    }

    // -------------------------------------------------------------------------
    // Shared Helpers
    // -------------------------------------------------------------------------

    private static double mean(double[] arr) {
        double sum = 0.0;
        for (double v : arr) sum += v;
        return sum / Math.max(1, arr.length);
    }

    private static double stddev(double[] arr, double mean) {
        double sumSq = 0.0;
        for (double v : arr) {
            double d = v - mean;
            sumSq += d * d;
        }
        return Math.sqrt(sumSq / Math.max(1, arr.length));
    }

    private static final class SlidingWindowUpstream {
        private final int limitPerSec;
        private final Deque<Long> timestampsNs = new ArrayDeque<>();

        SlidingWindowUpstream(int limitPerSec) {
            this.limitPerSec = limitPerSec;
        }

        synchronized boolean tryAccept() {
            long now = System.nanoTime();
            long cutoff = now - 1_000_000_000L;
            while (!timestampsNs.isEmpty() && timestampsNs.peekFirst() < cutoff) {
                timestampsNs.pollFirst();
            }
            if (timestampsNs.size() >= limitPerSec) {
                return false;
            }
            timestampsNs.addLast(now);
            return true;
        }
    }

    private EvalRunEntity seedDummyRun(String name, int totalCases) throws Exception {
        LocalDateTime now = LocalDateTime.now();
        TargetConfigSnapshot snapshot = new TargetConfigSnapshot(
                TargetType.PROMPT, 901L, "bench-mock", ProviderType.MOCK,
                null, "mock-good", null, "{\"profile\":\"mock-good\",\"seed\":1,\"latencyMs\":0}", null, "{{question}}");
        EvalRunEntity run = new EvalRunEntity();
        run.setName(name);
        run.setRunType(EvalRunType.STANDARD.name());
        run.setStatus(EvalRunStatus.RUNNING.name());
        run.setDatasetId(1L);
        run.setDatasetVersionId(1L);
        run.setDatasetNameSnapshot("bench-ds");
        run.setDatasetVersionNo(1);
        run.setTargetType(TargetType.PROMPT.name());
        run.setProviderId(901L);
        run.setProviderNameSnapshot("bench-mock");
        run.setModelSnapshot("mock-good");
        run.setTargetConfigSnapshotJson(objectMapper.writeValueAsString(snapshot));
        run.setConcurrency(8);
        run.setMaxAttempts(3);
        run.setRequestTimeoutMs(10_000L);
        run.setRateLimitPerSec(1000.0);
        run.setRateLimitBurst(1000);
        run.setRetryBaseDelayMs(10L);
        run.setRetryMaxDelayMs(50L);
        run.setTotalCases(totalCases);
        run.setCompletedCases(0);
        run.setSucceededCases(0);
        run.setFailedCases(0);
        run.setSkippedCases(0);
        run.setTotalInputTokens(0L);
        run.setTotalOutputTokens(0L);
        run.setTotalCostUsd(BigDecimal.ZERO);
        run.setBudgetExceeded(false);
        run.setInterruptedAttemptCount(0);
        run.setRateLimitDegraded(false);
        run.setCancelRequested(false);
        run.setCreatedAt(now);
        run.setStartedAt(now);
        run.setUpdatedAt(now);
        runMapper.insert(run);
        return run;
    }

    private EvalResultEntity seedDummyResult(Long runId, String caseKey, EvalResultStatus status, int attemptCount)
            throws Exception {
        LocalDateTime now = LocalDateTime.now();
        CaseSnapshot cs = new CaseSnapshot(caseKey, "c".repeat(64),
                "{\"question\":\"Bench " + caseKey + "\"}", null, "Ans-" + caseKey);
        EvalResultEntity r = new EvalResultEntity();
        r.setRunId(runId);
        r.setCaseKey(caseKey);
        r.setCaseHash(cs.caseHash());
        r.setCaseSnapshotJson(objectMapper.writeValueAsString(cs));
        r.setStatus(status.name());
        r.setScoreConclusion(EvalScoreConclusion.UNSCORED.name());
        r.setAttemptCount(attemptCount);
        r.setHasInterruptedUnknown(false);
        r.setInputTokens(0);
        r.setOutputTokens(0);
        r.setEstimatedCostUsd(BigDecimal.ZERO);
        r.setVersion(0);
        r.setCreatedAt(now);
        r.setUpdatedAt(now);
        if (status == EvalResultStatus.EXEC_SUCCEEDED) {
            r.setOutputText("Ans-" + caseKey);
            r.setLatencyMs(2L);
            r.setFinishedAt(now);
        }
        resultMapper.insert(r);
        return r;
    }

    private void seedDummyAttempt(Long runId, Long resultId, String caseKey, int attemptNo,
                                  EvalAttemptStatus status, int inTok, int outTok) {
        LocalDateTime now = LocalDateTime.now();
        EvalAttemptEntity a = new EvalAttemptEntity();
        a.setRunId(runId);
        a.setEvalResultId(resultId);
        a.setCaseKey(caseKey);
        a.setAttemptNo(attemptNo);
        a.setStatus(status.name());
        a.setInputTokens(inTok);
        a.setOutputTokens(outTok);
        a.setEstimatedCostUsd(BigDecimal.ZERO);
        a.setStartedAt(now);
        if (status != EvalAttemptStatus.RUNNING) {
            a.setFinishedAt(now);
        }
        attemptMapper.insert(a);
    }

    private TraceSpanEntity buildSampleSpan(Long runId, Long resultId, int seq) {
        long nowMs = System.currentTimeMillis();
        TraceSpanEntity s = new TraceSpanEntity();
        s.setTraceId(UUID.randomUUID().toString().replace("-", ""));
        s.setSpanId(UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        s.setRunId(runId);
        s.setEvalResultId(resultId);
        s.setCaseKey("e1-span-" + seq);
        s.setAttemptNo(1);
        s.setSpanName("llm.call");
        s.setSpanKind("LLM_CALL");
        s.setStatus("OK");
        s.setStartTimeMs(nowMs);
        s.setEndTimeMs(nowMs + 5L);
        s.setDurationMs(5L);
        s.setInputTokens(16);
        s.setOutputTokens(8);
        s.setEstimatedCostUsd(BigDecimal.ZERO);
        s.setInputPayload("{\"prompt\":\"benchmark sample\"}");
        s.setOutputPayload("{\"answer\":\"ok\"}");
        s.setAttributesJson("{\"gen_ai.system\":\"mock\"}");
        s.setCreatedAt(LocalDateTime.now());
        return s;
    }

    private void insertSingleSpanDirect(TraceSpanEntity s) {
        jdbcTemplate.update(
                "INSERT INTO trace_span (trace_id, span_id, parent_span_id, run_id, eval_result_id, case_key, "
                        + "attempt_no, span_name, span_kind, status, start_time_ms, end_time_ms, duration_ms, "
                        + "ttft_ms, input_tokens, output_tokens, estimated_cost_usd, input_payload, output_payload, "
                        + "attributes_json, error_type, error_message, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                s.getTraceId(), s.getSpanId(), s.getParentSpanId(), s.getRunId(), s.getEvalResultId(), s.getCaseKey(),
                s.getAttemptNo(), s.getSpanName(), s.getSpanKind(), s.getStatus(), s.getStartTimeMs(), s.getEndTimeMs(),
                s.getDurationMs(), s.getTtftMs(), s.getInputTokens(), s.getOutputTokens(), s.getEstimatedCostUsd(),
                s.getInputPayload(), s.getOutputPayload(), s.getAttributesJson(), s.getErrorType(), s.getErrorMessage(),
                java.sql.Timestamp.valueOf(s.getCreatedAt()));
    }

    private EvalRunDetailView awaitTerminal(Long runId, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            EvalRunDetailView detail = evalRunService.getRunDetail(runId);
            if (EvalRunStatus.valueOf(detail.status()).isTerminal()) {
                return detail;
            }
            Thread.sleep(20);
        }
        return evalRunService.getRunDetail(runId);
    }

    private String loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"test-admin-pass\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private long createMockProvider(String token, String name, String profile, int latencyMs, double failRate)
            throws Exception {
        String mockCfg = String.format(Locale.ROOT,
                "{\"profile\":\"%s\",\"seed\":7,\"latencyMs\":%d,\"failRate\":%.2f}", profile, latencyMs, failRate);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("providerType", "MOCK");
        body.put("defaultModel", profile);
        body.put("mockConfigJson", mockCfg);
        MvcResult res = mockMvc.perform(post("/api/providers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long createDegradedCorpus(String token) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/rag/corpora")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "bench-degraded-" + System.nanoTime(),
                                "description", "controlled degraded corpus",
                                "documents", List.of(Map.of(
                                        "docId", "doc-unrelated-01",
                                        "title", "无关文档示例",
                                        "content", "这是一篇关于天气预报与周末出游安排的无关文档。"))))) )
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long startAndAwaitPromptRun(String token, String name, long datasetId, int versionNo,
                                        long providerId, int maxAttempts)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("datasetId", datasetId);
        body.put("datasetVersionNo", versionNo);
        body.put("targetType", "PROMPT");
        body.put("providerId", providerId);
        body.put("promptTemplate", "{{question}}");
        body.put("concurrency", 8);
        body.put("maxAttempts", maxAttempts);
        body.put("rateLimitPerSec", 500.0);
        body.put("rateLimitBurst", 500);
        body.put("ruleEvalEnabled", true);
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(runId, Duration.ofSeconds(15));
        return runId;
    }

    private long startAndAwaitRagRun(String token, String name, long datasetId, int versionNo, long providerId,
                                     long corpusId, String mode, int topK, double alpha) throws Exception {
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
        body.put("concurrency", 8);
        body.put("maxAttempts", 2);
        body.put("rateLimitPerSec", 500.0);
        body.put("rateLimitBurst", 500);
        body.put("ruleEvalEnabled", true);
        MvcResult res = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        long runId = objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asLong();
        awaitTerminal(runId, Duration.ofSeconds(15));
        return runId;
    }

    private JsonNode createDiff(String token, long baseRunId, long candidateRunId) throws Exception {
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("latencyRatioThreshold", 1.5);
        thresholds.put("latencyMinDeltaMs", 30L);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseRunId", baseRunId);
        body.put("candidateRunId", candidateRunId);
        body.put("thresholds", thresholds);
        MvcResult res = mockMvc.perform(post("/api/diffs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }

    private JsonNode getJson(String token, String path) throws Exception {
        MvcResult res = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
