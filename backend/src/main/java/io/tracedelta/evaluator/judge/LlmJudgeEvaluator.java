package io.tracedelta.evaluator.judge;

import io.tracedelta.common.BizException;
import io.tracedelta.evaluator.EvaluationConfigSnapshot;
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
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.runner.RetryPolicy;
import io.tracedelta.runner.RunControlHandle;
import io.tracedelta.runner.ratelimit.RateLimiter;
import io.tracedelta.target.CaseSnapshot;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class LlmJudgeEvaluator {

    private static final Logger log = LoggerFactory.getLogger(LlmJudgeEvaluator.class);
    private static final int MAX_JUDGE_ATTEMPTS = 2;

    private final LlmClientRouter llmClientRouter;
    private final ProviderService providerService;
    private final RateLimiter rateLimiter;
    private final RetryPolicy retryPolicy;
    private final LlmJudgePromptBuilder promptBuilder;
    private final LlmJudgeResponseParser responseParser;

    public LlmJudgeEvaluator(
            LlmClientRouter llmClientRouter,
            ProviderService providerService,
            RateLimiter rateLimiter,
            RetryPolicy retryPolicy,
            LlmJudgePromptBuilder promptBuilder,
            LlmJudgeResponseParser responseParser) {
        this.llmClientRouter = llmClientRouter;
        this.providerService = providerService;
        this.rateLimiter = rateLimiter;
        this.retryPolicy = retryPolicy;
        this.promptBuilder = promptBuilder;
        this.responseParser = responseParser;
    }

    public LlmJudgeOutcome evaluate(
            EvalRunEntity run,
            EvaluationConfigSnapshot config,
            CaseSnapshot snapshot,
            String candidateOutput,
            RunControlHandle handle) {
        if (config == null || !config.llmJudgeEnabled() || config.judgeProviderId() == null
                || config.judgeProviderType() == null) {
            return LlmJudgeOutcome.failure(
                    "unknown", 0L, 0, 0, BigDecimal.ZERO, "JUDGE_MISCONFIGURED", "LLM Judge 配置缺失");
        }

        String judgeModel = config.judgeModel() == null ? "unknown" : config.judgeModel();
        String apiKeyPlain = null;
        if (config.judgeProviderType() == ProviderType.OPENAI_COMPATIBLE) {
            try {
                ProviderConfigEntity liveProvider = providerService.getEntity(config.judgeProviderId());
                apiKeyPlain = providerService.decryptApiKey(liveProvider);
            } catch (BizException ex) {
                return LlmJudgeOutcome.failure(
                        judgeModel, 0L, 0, 0, BigDecimal.ZERO, "PROVIDER_UNAVAILABLE",
                        "LLM Judge 渠道不可用: " + ex.getMessage());
            }
        }

        ProviderConfigEntity snapshotProvider = new ProviderConfigEntity();
        snapshotProvider.setId(config.judgeProviderId());
        snapshotProvider.setName(config.judgeProviderName());
        snapshotProvider.setProviderType(config.judgeProviderType().name());
        snapshotProvider.setBaseUrl(config.judgeBaseUrl());
        snapshotProvider.setDefaultModel(judgeModel);
        snapshotProvider.setPricingJson(config.judgePricingJson());
        snapshotProvider.setMockConfigJson(config.judgeMockConfigJson());

        List<LlmMessage> messages = promptBuilder.buildMessages(snapshot, candidateOutput, config.judgePromptTemplate());

        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("judgeMode", "true");
        metadata.put("candidateOutput", candidateOutput == null ? "" : candidateOutput);
        if (snapshot != null && snapshot.referenceAnswer() != null) {
            metadata.put("referenceAnswer", snapshot.referenceAnswer());
        }

        String rateLimitKey = "provider:" + config.judgeProviderId();
        double ratePerSec = run.getRateLimitPerSec() == null ? 20.0 : run.getRateLimitPerSec();
        int burst = run.getRateLimitBurst() == null ? 20 : run.getRateLimitBurst();
        Duration timeout = Duration.ofMillis(run.getRequestTimeoutMs() == null ? 30_000L : run.getRequestTimeoutMs());
        long baseDelayMs = run.getRetryBaseDelayMs() == null ? 200L : run.getRetryBaseDelayMs();
        long maxDelayMs = run.getRetryMaxDelayMs() == null ? 2000L : run.getRetryMaxDelayMs();

        BooleanSupplier cancelCheck = handle != null ? handle::isCancelRequested : () -> false;
        AtomicBoolean degradedFlag = handle != null ? handle.rateLimitDegradedFlag() : new AtomicBoolean(false);
        LlmClient client = llmClientRouter.forType(config.judgeProviderType());

        long totalLatencyMs = 0L;
        int totalInTokens = 0;
        int totalOutTokens = 0;
        BigDecimal totalCost = BigDecimal.ZERO;
        CostAccountingStatus totalCostStatus = CostAccountingStatus.KNOWN_ZERO;
        LlmResponse lastResponse = null;

        for (int attempt = 1; attempt <= MAX_JUDGE_ATTEMPTS; attempt++) {
            boolean gotToken = rateLimiter.acquireBlocking(
                    rateLimitKey, ratePerSec, burst, cancelCheck, degradedFlag);
            if (!gotToken) {
                return LlmJudgeOutcome.failure(
                        judgeModel, totalLatencyMs, totalInTokens, totalOutTokens,
                        totalCostStatus == CostAccountingStatus.UNKNOWN ? null : totalCost,
                        "CANCELLED", "LLM Judge 等待限流令牌时被取消", totalCostStatus);
            }

            LlmRequest request = new LlmRequest(
                    judgeModel,
                    messages,
                    (snapshot == null ? "case" : snapshot.caseKey()) + "#judge",
                    attempt,
                    metadata,
                    timeout);

            try {
                lastResponse = client.chat(snapshotProvider, apiKeyPlain, request);
            } catch (Exception ex) {
                log.warn("Unexpected LLM Judge client exception run={} model={}: {}", run.getId(), judgeModel, ex.getMessage());
                lastResponse = LlmResponse.failure(0L, LlmErrorType.HTTP_ERROR, "LLM Judge 调用异常: " + ex.getMessage());
            }

            totalLatencyMs += lastResponse.latencyMs();
            totalInTokens += lastResponse.inputTokens();
            totalOutTokens += lastResponse.outputTokens();
            totalCostStatus = CostAccountingStatus.combine(totalCostStatus, lastResponse.costStatus());
            if (lastResponse.estimatedCost() != null) {
                totalCost = totalCost.add(lastResponse.estimatedCost());
            }

            if (lastResponse.errorType() == LlmErrorType.NONE) {
                LlmJudgeResponseParser.ParsedJudgeVerdict verdict =
                        responseParser.parse(lastResponse.content(), config.effectivePassMinRawScore());
                BigDecimal finalCost = totalCostStatus == CostAccountingStatus.UNKNOWN ? null : totalCost;
                if (!verdict.valid()) {
                    return LlmJudgeOutcome.failure(
                            judgeModel, totalLatencyMs, totalInTokens, totalOutTokens, finalCost,
                            "PARSE_ERROR", verdict.reason(), totalCostStatus);
                }
                return new LlmJudgeOutcome(
                        verdict.rawScore(),
                        verdict.normalizedScore(),
                        verdict.passed(),
                        verdict.reason(),
                        judgeModel,
                        totalLatencyMs,
                        totalInTokens,
                        totalOutTokens,
                        finalCost,
                        null,
                        totalCostStatus);
            }

            boolean retryable = retryPolicy.isRetryable(lastResponse.errorType(), lastResponse.errorMessage());
            if (!retryable || attempt == MAX_JUDGE_ATTEMPTS || cancelCheck.getAsBoolean()) {
                break;
            }
            long delay = retryPolicy.computeDelayMs(attempt, baseDelayMs, maxDelayMs);
            if (!retryPolicy.sleepBackoff(delay, cancelCheck)) {
                break;
            }
        }

        String errType = lastResponse == null ? "HTTP_ERROR" : lastResponse.errorType().name();
        String errMsg = lastResponse == null ? "未知错误" : lastResponse.errorMessage();
        return LlmJudgeOutcome.failure(
                judgeModel, totalLatencyMs, totalInTokens, totalOutTokens,
                totalCostStatus == CostAccountingStatus.UNKNOWN ? null : totalCost,
                errType, "LLM Judge 调用失败 (" + errType + "): " + errMsg, totalCostStatus);
    }
}
