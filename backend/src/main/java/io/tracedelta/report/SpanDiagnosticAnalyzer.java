package io.tracedelta.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvalScoreEntity;
import io.tracedelta.runner.EvalResultEntity;
import io.tracedelta.runner.EvalResultStatus;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.trace.SpanKind;
import io.tracedelta.trace.SpanStatus;
import io.tracedelta.trace.TraceSpanEntity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SpanDiagnosticAnalyzer {

    private static final Set<String> STEP_KINDS = Set.of(
            SpanKind.PROMPT_RENDER.name(),
            SpanKind.TEMPLATE_RENDER.name(),
            SpanKind.RETRIEVAL.name(),
            SpanKind.LLM_CALL.name(),
            SpanKind.HTTP_CALL.name(),
            SpanKind.EVALUATOR.name());

    private final ObjectMapper objectMapper;

    public SpanDiagnosticAnalyzer() {
        this(new ObjectMapper());
    }

    @Autowired
    public SpanDiagnosticAnalyzer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public CaseDiagnostics analyze(
            EvalRunEntity baseRun,
            EvalRunEntity candRun,
            EvalResultEntity baseRes,
            EvalResultEntity candRes,
            List<EvalScoreEntity> baseScores,
            List<EvalScoreEntity> candScores,
            List<TraceSpanEntity> baseSpans,
            List<TraceSpanEntity> candSpans,
            boolean fairComparison) {
        List<DiagnosticClue> clues = new ArrayList<>();
        String primaryStep = null;

        List<EvalScoreEntity> safeBaseScores = baseScores == null ? List.of() : baseScores;
        List<EvalScoreEntity> safeCandScores = candScores == null ? List.of() : candScores;
        List<TraceSpanEntity> safeBaseSpans = baseSpans == null ? List.of() : baseSpans;
        List<TraceSpanEntity> safeCandSpans = candSpans == null ? List.of() : candSpans;

        // 1. Execution errors / timeouts in candidate spans or result
        TraceSpanEntity candErrSpan = findPrimaryErrorSpan(safeCandSpans);
        boolean candFailedExec = !EvalResultStatus.EXEC_SUCCEEDED.name().equals(candRes.getStatus());
        if (candErrSpan != null || candFailedExec) {
            String kind = candErrSpan != null ? candErrSpan.getSpanKind() : "EXECUTION";
            String errType = candErrSpan != null && candErrSpan.getErrorType() != null
                    ? candErrSpan.getErrorType()
                    : (candRes.getErrorType() != null ? candRes.getErrorType() : candRes.getStatus());
            String errMsg = candErrSpan != null && candErrSpan.getErrorMessage() != null
                    ? candErrSpan.getErrorMessage()
                    : candRes.getErrorMessage();
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("errorType", errType);
            if (errMsg != null) {
                ev.put("errorMessage", errMsg);
            }
            if (candErrSpan != null && candErrSpan.getSpanId() != null) {
                ev.put("candidateSpanId", candErrSpan.getSpanId());
            }
            clues.add(new DiagnosticClue(
                    "EXEC_ERROR",
                    "HIGH",
                    RegressionDimension.RELIABILITY.name(),
                    kind,
                    "执行阶段 " + kind + " 出现异常（" + errType + "）" + (errMsg != null ? "：" + trimMsg(errMsg) : ""),
                    ev));
            primaryStep = kind;
        }

        // 2. Retry amplification
        int baseAttempts = baseRes.getAttemptCount() == null ? 0 : baseRes.getAttemptCount();
        int candAttempts = candRes.getAttemptCount() == null ? 0 : candRes.getAttemptCount();
        if (candAttempts > baseAttempts && candAttempts > 1) {
            clues.add(new DiagnosticClue(
                    "RETRY_AMPLIFICATION",
                    "MEDIUM",
                    RegressionDimension.RELIABILITY.name(),
                    SpanKind.ATTEMPT.name(),
                    "重试次数由 " + baseAttempts + " 次增至 " + candAttempts + " 次",
                    Map.of("baseAttempts", baseAttempts, "candidateAttempts", candAttempts)));
        }

        // 2b. RAG retrieval missing expected documents (Spec 4.11 C)
        TraceSpanEntity baseRetSpan = findLatestSpanByKind(safeBaseSpans, SpanKind.RETRIEVAL.name());
        TraceSpanEntity candRetSpan = findLatestSpanByKind(safeCandSpans, SpanKind.RETRIEVAL.name());
        if (candRetSpan != null) {
            JsonNode candRetAttrs = parseJsonQuietly(candRetSpan.getAttributesJson());
            JsonNode baseRetAttrs = baseRetSpan == null ? null : parseJsonQuietly(baseRetSpan.getAttributesJson());
            List<String> candMissing = readStringList(candRetAttrs, "tracedelta.rag.missing_doc_ids");
            if (!candMissing.isEmpty()) {
                List<String> baseRetrieved = readStringList(baseRetAttrs, "tracedelta.rag.retrieved_doc_ids");
                List<String> candRetrieved = readStringList(candRetAttrs, "tracedelta.rag.retrieved_doc_ids");
                List<String> expectedDocs = readStringList(candRetAttrs, "tracedelta.rag.expected_doc_ids");
                Double baseRecall = readDoubleOrNull(baseRetAttrs, "tracedelta.rag.recall_at_k");
                Double candRecall = readDoubleOrNull(candRetAttrs, "tracedelta.rag.recall_at_k");
                Double baseMrr = readDoubleOrNull(baseRetAttrs, "tracedelta.rag.mrr");
                Double candMrr = readDoubleOrNull(candRetAttrs, "tracedelta.rag.mrr");

                boolean recallDropped = baseRecall != null && candRecall != null && candRecall < baseRecall;
                String severity = (recallDropped || baseRetAttrs == null || candRecall == null || candRecall == 0.0)
                        ? "HIGH" : "MEDIUM";
                StringBuilder msg = new StringBuilder("新版本检索未命中参考文档（缺失：")
                        .append(String.join(", ", candMissing)).append("）");
                if (baseRecall != null && candRecall != null) {
                    msg.append(String.format("；Recall@K 由 %.2f 变为 %.2f", baseRecall, candRecall));
                }

                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("expectedDocIds", expectedDocs);
                ev.put("missingDocIds", candMissing);
                ev.put("baseRetrievedDocIds", baseRetrieved);
                ev.put("candidateRetrievedDocIds", candRetrieved);
                if (baseRecall != null) ev.put("baseRecallAtK", baseRecall);
                if (candRecall != null) ev.put("candidateRecallAtK", candRecall);
                if (baseMrr != null) ev.put("baseMrr", baseMrr);
                if (candMrr != null) ev.put("candidateMrr", candMrr);

                clues.add(new DiagnosticClue(
                        "RAG_MISSING_EXPECTED_DOC",
                        severity,
                        RegressionDimension.FUNCTIONAL.name(),
                        SpanKind.RETRIEVAL.name(),
                        msg.toString(),
                        ev));
                if (primaryStep == null) {
                    primaryStep = SpanKind.RETRIEVAL.name();
                }
            }
        }

        // 3. First newly failed (or first failed) assertion
        EvalScoreEntity firstFailed = findFirstFailedAssertion(safeBaseScores, safeCandScores);
        if (firstFailed != null) {
            boolean newlyFailed = isNewlyFailed(safeBaseScores, firstFailed);
            String prefix = newlyFailed ? "首个新增失败断言" : "首个失败断言";
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("assertionIndex", firstFailed.getAssertionIndex());
            ev.put("evaluatorType", firstFailed.getEvaluatorType());
            ev.put("newlyFailed", newlyFailed);
            if (firstFailed.getReason() != null) {
                ev.put("reason", firstFailed.getReason());
            }
            clues.add(new DiagnosticClue(
                    "FIRST_FAILED_ASSERTION",
                    newlyFailed ? "HIGH" : "MEDIUM",
                    RegressionDimension.FUNCTIONAL.name(),
                    SpanKind.EVALUATOR.name(),
                    prefix + " #" + firstFailed.getAssertionIndex() + "（" + firstFailed.getEvaluatorType() + "）："
                            + trimMsg(firstFailed.getReason()),
                    ev));
            if (primaryStep == null) {
                primaryStep = SpanKind.EVALUATOR.name();
            }
        }

        // 4. Span-by-span latency comparison (largest positive step delta)
        Map<String, Long> baseDurByKind = aggregateLatestAttemptDurationByKind(safeBaseSpans);
        Map<String, Long> candDurByKind = aggregateLatestAttemptDurationByKind(safeCandSpans);
        String slowestKind = null;
        long maxPosDelta = 0L;
        long slowestBase = 0L;
        long slowestCand = 0L;
        for (Map.Entry<String, Long> entry : candDurByKind.entrySet()) {
            String kind = entry.getKey();
            long cDur = entry.getValue();
            long bDur = baseDurByKind.getOrDefault(kind, 0L);
            long delta = cDur - bDur;
            if (delta > maxPosDelta) {
                maxPosDelta = delta;
                slowestKind = kind;
                slowestBase = bDur;
                slowestCand = cDur;
            }
        }
        if (slowestKind != null && maxPosDelta >= 20L
                && (slowestBase == 0L || (double) slowestCand / slowestBase >= 1.30)) {
            String ratioText = slowestBase > 0L
                    ? BigDecimal.valueOf(slowestCand)
                            .divide(BigDecimal.valueOf(slowestBase), 2, RoundingMode.HALF_UP) + "x"
                    : "新增耗时";
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("baseDurationMs", slowestBase);
            ev.put("candidateDurationMs", slowestCand);
            ev.put("deltaMs", maxPosDelta);
            clues.add(new DiagnosticClue(
                    "SPAN_LATENCY_DELTA",
                    maxPosDelta >= 100L ? "HIGH" : "MEDIUM",
                    RegressionDimension.PERFORMANCE.name(),
                    slowestKind,
                    "耗时差异最大步骤为 " + slowestKind + "：由 " + slowestBase + "ms 增至 " + slowestCand
                            + "ms（" + ratioText + "，+" + maxPosDelta + "ms）",
                    ev));
            if (primaryStep == null) {
                primaryStep = slowestKind;
            }
        }

        // 5. Token growth
        int baseIn = nz(baseRes.getInputTokens());
        int baseOut = nz(baseRes.getOutputTokens());
        int candIn = nz(candRes.getInputTokens());
        int candOut = nz(candRes.getOutputTokens());
        int baseTok = baseIn + baseOut;
        int candTok = candIn + candOut;
        int tokDelta = candTok - baseTok;
        if (tokDelta >= 20 && (baseTok == 0 || (double) candTok / baseTok >= 1.30)) {
            clues.add(new DiagnosticClue(
                    "TOKEN_GROWTH",
                    "MEDIUM",
                    RegressionDimension.COST.name(),
                    SpanKind.LLM_CALL.name(),
                    "Token 消耗由 " + baseTok + " 增至 " + candTok
                            + "（输入 " + signed(candIn - baseIn) + "，输出 " + signed(candOut - baseOut) + "）",
                    Map.of(
                            "baseTotalTokens", baseTok,
                            "candidateTotalTokens", candTok,
                            "inputTokenDelta", candIn - baseIn,
                            "outputTokenDelta", candOut - baseOut)));
            if (primaryStep == null) {
                primaryStep = SpanKind.LLM_CALL.name();
            }
        }

        // 6. Output length drastic change (e.g. truncation or verbosity spike)
        if (EvalResultStatus.EXEC_SUCCEEDED.name().equals(baseRes.getStatus())
                && EvalResultStatus.EXEC_SUCCEEDED.name().equals(candRes.getStatus())) {
            int baseLen = baseRes.getOutputText() == null ? 0 : baseRes.getOutputText().length();
            int candLen = candRes.getOutputText() == null ? 0 : candRes.getOutputText().length();
            boolean dramaticDrop = baseLen >= 10 && candLen <= baseLen / 2;
            boolean dramaticGrow = baseLen >= 10 && candLen >= baseLen * 2 && (candLen - baseLen) >= 30;
            boolean becameEmpty = baseLen > 0 && candLen == 0;
            if (dramaticDrop || dramaticGrow || becameEmpty) {
                clues.add(new DiagnosticClue(
                        "OUTPUT_LENGTH_DELTA",
                        "INFO",
                        RegressionDimension.QUALITY.name(),
                        null,
                        "输出长度由 " + baseLen + " 字符变为 " + candLen + " 字符（" + signed(candLen - baseLen) + "）",
                        Map.of("baseOutputChars", baseLen, "candidateOutputChars", candLen)));
            }
        }

        // 7. Fairness warning
        if (!fairComparison) {
            clues.add(new DiagnosticClue(
                    "CASE_HASH_CHANGED",
                    "MEDIUM",
                    "FAIRNESS",
                    null,
                    "用例内容哈希（case_hash）已变更，对比结论仅供参考（非严格公平对比）",
                    Map.of(
                            "baseCaseHash", baseRes.getCaseHash() == null ? "" : baseRes.getCaseHash(),
                            "candidateCaseHash", candRes.getCaseHash() == null ? "" : candRes.getCaseHash())));
        }

        // 8. Incomplete trace warning
        if (Boolean.TRUE.equals(baseRun.getTraceIncomplete()) || Boolean.TRUE.equals(candRun.getTraceIncomplete())) {
            clues.add(new DiagnosticClue(
                    "TRACE_INCOMPLETE",
                    "INFO",
                    "OBSERVABILITY",
                    null,
                    "部分 Trace Span 因异步写入背压被丢弃，步骤级耗时诊断可能不完整",
                    Map.of(
                            "baseTraceIncomplete", Boolean.TRUE.equals(baseRun.getTraceIncomplete()),
                            "candidateTraceIncomplete", Boolean.TRUE.equals(candRun.getTraceIncomplete()))));
        }

        clues.sort(Comparator
                .comparingInt((DiagnosticClue c) -> severityRank(c.severity()))
                .thenComparing(DiagnosticClue::code));

        return new CaseDiagnostics(primaryStep, clues);
    }

    private TraceSpanEntity findLatestSpanByKind(List<TraceSpanEntity> spans, String spanKind) {
        TraceSpanEntity latest = null;
        int maxAttempt = -1;
        for (TraceSpanEntity s : spans) {
            if (!spanKind.equals(s.getSpanKind())) {
                continue;
            }
            int att = s.getAttemptNo() == null ? 0 : s.getAttemptNo();
            if (att >= maxAttempt) {
                maxAttempt = att;
                latest = s;
            }
        }
        return latest;
    }

    private JsonNode parseJsonQuietly(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<String> readStringList(JsonNode node, String field) {
        if (node == null || !node.has(field) || !node.get(field).isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node.get(field)) {
            if (item.isTextual() && !item.asText().isBlank()) {
                out.add(item.asText());
            }
        }
        return out;
    }

    private static Double readDoubleOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isNumber()) {
            return null;
        }
        return node.get(field).asDouble();
    }

    private TraceSpanEntity findPrimaryErrorSpan(List<TraceSpanEntity> spans) {
        TraceSpanEntity candidate = null;
        for (TraceSpanEntity s : spans) {
            if (!SpanStatus.ERROR.name().equals(s.getStatus())) {
                continue;
            }
            if (STEP_KINDS.contains(s.getSpanKind())) {
                candidate = s; // prefer latest attempt operational error span
            } else if (candidate == null) {
                candidate = s;
            }
        }
        return candidate;
    }

    private EvalScoreEntity findFirstFailedAssertion(
            List<EvalScoreEntity> baseScores, List<EvalScoreEntity> candScores) {
        EvalScoreEntity firstAnyFail = null;
        for (EvalScoreEntity cs : candScores) {
            if (Boolean.FALSE.equals(cs.getPassed())) {
                if (firstAnyFail == null) {
                    firstAnyFail = cs;
                }
                if (isNewlyFailed(baseScores, cs)) {
                    return cs;
                }
            }
        }
        return firstAnyFail;
    }

    private boolean isNewlyFailed(List<EvalScoreEntity> baseScores, EvalScoreEntity candFailed) {
        for (EvalScoreEntity bs : baseScores) {
            if (bs.getAssertionIndex() != null
                    && bs.getAssertionIndex().equals(candFailed.getAssertionIndex())
                    && bs.getEvaluatorType() != null
                    && bs.getEvaluatorType().equals(candFailed.getEvaluatorType())) {
                return Boolean.TRUE.equals(bs.getPassed());
            }
        }
        return false;
    }

    private Map<String, Long> aggregateLatestAttemptDurationByKind(List<TraceSpanEntity> spans) {
        int maxAttempt = 0;
        for (TraceSpanEntity s : spans) {
            if (s.getAttemptNo() != null && s.getAttemptNo() > maxAttempt) {
                maxAttempt = s.getAttemptNo();
            }
        }
        Map<String, Long> durations = new HashMap<>();
        for (TraceSpanEntity s : spans) {
            if (!STEP_KINDS.contains(s.getSpanKind())) {
                continue;
            }
            int att = s.getAttemptNo() == null ? 0 : s.getAttemptNo();
            if (maxAttempt > 0 && att != maxAttempt && !SpanKind.EVALUATOR.name().equals(s.getSpanKind())) {
                continue;
            }
            long dur = s.getDurationMs() == null ? 0L : s.getDurationMs();
            durations.merge(s.getSpanKind(), dur, Long::sum);
        }
        return durations;
    }

    private static int severityRank(String severity) {
        return switch (severity == null ? "" : severity) {
            case "HIGH" -> 0;
            case "MEDIUM" -> 1;
            default -> 2;
        };
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String signed(int delta) {
        return delta >= 0 ? "+" + delta : String.valueOf(delta);
    }

    private static String trimMsg(String msg) {
        if (msg == null || msg.isBlank()) {
            return "";
        }
        return msg.length() <= 140 ? msg : msg.substring(0, 140) + "...";
    }
}
