package io.tracedelta.provider.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.runner.CostAccountingStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class MockLlmClient implements LlmClient {

    private static final BigDecimal ONE_THOUSAND = BigDecimal.valueOf(1000);

    private final ObjectMapper objectMapper;

    public MockLlmClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public LlmResponse chat(ProviderConfigEntity provider, String apiKeyPlain, LlmRequest request) {
        long startNanos = System.nanoTime();
        MockSettings settings;
        try {
            settings = parseSettings(provider.getMockConfigJson(), provider.getDefaultModel());
        } catch (IllegalArgumentException ex) {
            return LlmResponse.failure(elapsedMs(startNanos), LlmErrorType.MALFORMED_RESPONSE, "Invalid mock configuration");
        }
        String caseKey = request.caseKey() == null ? "default" : request.caseKey();

        if (settings.latencyMs() > 0) {
            sleepMillis(settings.latencyMs());
        }

        if (settings.profile() == MockProfile.MOCK_FLAKY && request.attemptNo() < 3) {
            long h = stableHash(settings.seed() + "|" + caseKey + "|" + request.attemptNo());
            long threshold = Math.round(settings.failRate() * 1000.0);
            if ((h % 1000L) < threshold) {
                LlmErrorType err = ((h & 1L) == 1L) ? LlmErrorType.RATE_LIMITED : LlmErrorType.TIMEOUT;
                long elapsed = elapsedMs(startNanos);
                return LlmResponse.failure(elapsed, err, "Simulated mock failure: " + err.name());
            }
        }

        String outputText;
        if ("true".equalsIgnoreCase(request.metadata().get("judgeMode"))) {
            outputText = resolveMockJudgeJson(settings, caseKey, request);
        } else {
            String baseText = resolveBaseAnswer(request);
            outputText = baseText;
            if (settings.profile() == MockProfile.MOCK_SLOPPY) {
                long h = stableHash(settings.seed() + "|" + caseKey);
                if ((h % 100L) < 40L) {
                    outputText = "{\"answer\": \"";
                }
            }
        }

        int inputTokens = estimateInputTokens(request);
        int outputTokens = estimateTokens(outputText);
        BigDecimal cost = computeCost(provider.getPricingJson(), inputTokens, outputTokens);
        CostAccountingStatus costStatus = (provider.getPricingJson() != null && !provider.getPricingJson().isBlank() && cost.signum() > 0)
                ? CostAccountingStatus.ESTIMATED
                : CostAccountingStatus.KNOWN_ZERO;
        return LlmResponse.ok(outputText, elapsedMs(startNanos), inputTokens, outputTokens, cost, costStatus);
    }

    private String resolveBaseAnswer(LlmRequest request) {
        if ("false".equalsIgnoreCase(request.metadata().get("ragContextHit"))) {
            return "根据当前检索到的参考片段，知识库中未找到足够依据回答该问题。";
        }
        String ref = request.metadata().get("referenceAnswer");
        if (ref != null && !ref.isEmpty()) {
            return ref;
        }
        String lastUser = "";
        for (int i = request.messages().size() - 1; i >= 0; i--) {
            LlmMessage msg = request.messages().get(i);
            if ("user".equalsIgnoreCase(msg.role())) {
                lastUser = msg.content() == null ? "" : msg.content();
                break;
            }
        }
        return "[mock] " + lastUser;
    }

    private String resolveMockJudgeJson(MockSettings settings, String caseKey, LlmRequest request) {
        if (settings.profile() == MockProfile.MOCK_SLOPPY) {
            long h = stableHash(settings.seed() + "|judge|" + caseKey);
            if ((h % 100L) < 35L) {
                return "{\"score\": 2, \"reason\": \"[mock-sloppy] 判定回答存在明显偏差\"}";
            }
        }
        String candidate = request.metadata().getOrDefault("candidateOutput", "").trim();
        String ref = request.metadata().getOrDefault("referenceAnswer", "").trim();
        if (candidate.isEmpty() || candidate.equals("{\"answer\": \"")) {
            return "{\"score\": 1, \"reason\": \"[mock-judge] 候选输出为空或格式截断\"}";
        }
        if (ref.isEmpty()) {
            return "{\"score\": 4, \"reason\": \"[mock-judge] 候选回答内容完整且结构清晰\"}";
        }
        if (candidate.equals(ref) || candidate.contains(ref)) {
            return "{\"score\": 5, \"reason\": \"[mock-judge] 候选回答与参考答案完全一致\"}";
        }
        double jaccard = bigramJaccard(candidate, ref);
        int score;
        String reason;
        if (jaccard >= 0.70) {
            score = 5;
            reason = "[mock-judge] 语义与关键信息高度一致";
        } else if (jaccard >= 0.45) {
            score = 4;
            reason = "[mock-judge] 核心要点准确，表达略有差异";
        } else if (jaccard >= 0.22) {
            score = 3;
            reason = "[mock-judge] 包含部分要点但存在明显遗漏";
        } else if (jaccard > 0.05) {
            score = 2;
            reason = "[mock-judge] 仅少量词项重叠，偏离参考答案";
        } else {
            score = 1;
            reason = "[mock-judge] 回答与参考答案无关或错误";
        }
        return "{\"score\": " + score + ", \"reason\": \"" + reason + "\"}";
    }

    private static double bigramJaccard(String a, String b) {
        Set<String> sa = extractBigrams(a);
        Set<String> sb = extractBigrams(b);
        if (sa.isEmpty() || sb.isEmpty()) {
            return 0.0;
        }
        int inter = 0;
        for (String gram : sa) {
            if (sb.contains(gram)) {
                inter++;
            }
        }
        int union = sa.size() + sb.size() - inter;
        return union == 0 ? 0.0 : (double) inter / union;
    }

    private static Set<String> extractBigrams(String text) {
        String clean = text.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}，。！？、；：“”‘’（）【】《》]+", "");
        Set<String> grams = new HashSet<>();
        if (clean.length() == 1) {
            grams.add(clean);
            return grams;
        }
        for (int i = 0; i < clean.length() - 1; i++) {
            grams.add(clean.substring(i, i + 2));
        }
        return grams;
    }

    private MockSettings parseSettings(String mockConfigJson, String defaultModel) {
        if (mockConfigJson == null || mockConfigJson.isBlank()) {
            MockProfile fallback = tryProfile(defaultModel);
            long defaultLatency = fallback == MockProfile.MOCK_SLOW ? 2000L : 0L;
            return new MockSettings(fallback, 0L, defaultLatency, 0.5);
        }
        try {
            JsonNode root = objectMapper.readTree(mockConfigJson);
            MockProfile profile = root.hasNonNull("profile")
                    ? MockProfile.fromName(root.get("profile").asText())
                    : tryProfile(defaultModel);
            long seed = root.hasNonNull("seed") ? root.get("seed").asLong() : 0L;
            long defaultLatency = profile == MockProfile.MOCK_SLOW ? 2000L : 0L;
            long latencyMs = root.hasNonNull("latencyMs") ? root.get("latencyMs").asLong() : defaultLatency;
            double failRate = root.hasNonNull("failRate") ? root.get("failRate").asDouble() : 0.5;
            return new MockSettings(profile, seed, Math.max(0L, latencyMs), Math.max(0.0, Math.min(1.0, failRate)));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid mock_config_json: " + ex.getMessage(), ex);
        }
    }

    private MockProfile tryProfile(String raw) {
        try {
            return MockProfile.fromName(raw);
        } catch (IllegalArgumentException ex) {
            return MockProfile.MOCK_GOOD;
        }
    }

    static long stableHash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest, 0, 8).getLong() & Long.MAX_VALUE;
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    private int estimateInputTokens(LlmRequest request) {
        int chars = 0;
        for (LlmMessage message : request.messages()) {
            if (message.content() != null) {
                chars += message.content().length();
            }
        }
        return chars == 0 ? 0 : (chars + 3) / 4;
    }

    private BigDecimal computeCost(String pricingJson, int inputTokens, int outputTokens) {
        if (pricingJson == null || pricingJson.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            JsonNode node = objectMapper.readTree(pricingJson);
            BigDecimal inRate = node.hasNonNull("inputPer1k") ? node.get("inputPer1k").decimalValue() : BigDecimal.ZERO;
            BigDecimal outRate = node.hasNonNull("outputPer1k") ? node.get("outputPer1k").decimalValue() : BigDecimal.ZERO;
            BigDecimal inCost = BigDecimal.valueOf(inputTokens).multiply(inRate).divide(ONE_THOUSAND, 8, RoundingMode.HALF_UP);
            BigDecimal outCost = BigDecimal.valueOf(outputTokens).multiply(outRate).divide(ONE_THOUSAND, 8, RoundingMode.HALF_UP);
            return inCost.add(outCost).stripTrailingZeros();
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private void sleepMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private record MockSettings(MockProfile profile, long seed, long latencyMs, double failRate) {}
}
