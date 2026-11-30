package io.tracedelta.rag;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.runner.EvalRunEntity;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.trace.SpanKind;
import io.tracedelta.trace.TraceSpanEntity;
import io.tracedelta.trace.TraceSpanMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class RagMetricsAggregator {

    private final TraceSpanMapper traceSpanMapper;
    private final ObjectMapper objectMapper;

    public RagMetricsAggregator(TraceSpanMapper traceSpanMapper, ObjectMapper objectMapper) {
        this.traceSpanMapper = traceSpanMapper;
        this.objectMapper = objectMapper;
    }

    public RagRunMetricsView aggregate(EvalRunEntity run) {
        TargetConfigSnapshot cfg = parseTargetConfig(run.getTargetConfigSnapshotJson());
        List<TraceSpanEntity> spans = traceSpanMapper.selectList(
                new LambdaQueryWrapper<TraceSpanEntity>()
                        .eq(TraceSpanEntity::getRunId, run.getId())
                        .eq(TraceSpanEntity::getSpanKind, SpanKind.RETRIEVAL.name())
                        .orderByAsc(TraceSpanEntity::getAttemptNo)
                        .orderByAsc(TraceSpanEntity::getId));

        // Keep latest attempt RETRIEVAL span per evalResultId
        Map<Long, TraceSpanEntity> latestByResult = new LinkedHashMap<>();
        for (TraceSpanEntity s : spans) {
            latestByResult.put(s.getEvalResultId(), s);
        }

        int totalSpans = latestByResult.size();
        int evaluatedCases = 0;
        int hitCount = 0;
        double recallSum = 0.0;
        double mrrSum = 0.0;
        long latencySum = 0L;

        for (TraceSpanEntity s : latestByResult.values()) {
            latencySum += s.getDurationMs() == null ? 0L : s.getDurationMs();
            JsonNode attrs = parseJson(s.getAttributesJson());
            if (attrs != null && attrs.hasNonNull("tracedelta.rag.hit_at_k")) {
                evaluatedCases++;
                if (attrs.get("tracedelta.rag.hit_at_k").asBoolean()) {
                    hitCount++;
                }
                recallSum += attrs.path("tracedelta.rag.recall_at_k").asDouble(0.0);
                mrrSum += attrs.path("tracedelta.rag.mrr").asDouble(0.0);
            }
        }

        Double hitRate = evaluatedCases > 0 ? round4((double) hitCount / evaluatedCases) : null;
        Double avgRecall = evaluatedCases > 0 ? round4(recallSum / evaluatedCases) : null;
        Double mrr = evaluatedCases > 0 ? round4(mrrSum / evaluatedCases) : null;
        Long avgLat = totalSpans > 0 ? Math.round((double) latencySum / totalSpans) : null;

        return new RagRunMetricsView(
                run.getId(),
                cfg == null ? run.getRagCorpusId() : cfg.ragCorpusId(),
                cfg == null ? null : cfg.ragCorpusName(),
                cfg == null ? null : cfg.ragRetrievalMode(),
                cfg == null ? null : cfg.ragTopK(),
                cfg == null ? null : cfg.ragHybridAlpha(),
                totalSpans,
                evaluatedCases,
                hitRate,
                avgRecall,
                mrr,
                avgLat);
    }

    private TargetConfigSnapshot parseTargetConfig(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, TargetConfigSnapshot.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
