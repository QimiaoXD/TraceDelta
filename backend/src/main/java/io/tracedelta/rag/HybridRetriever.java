package io.tracedelta.rag;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Min-max normalized linear hybrid fusion: score = alpha * norm(vec) + (1 - alpha) * norm(bm25).
 */
@Component
public class HybridRetriever {

    public Map<Long, Double> fuse(Map<Long, Double> bm25Scores, Map<Long, Double> vectorScores, double alpha) {
        double clampedAlpha = Math.max(0.0, Math.min(1.0, alpha));
        Map<Long, Double> normBm25 = minMaxNormalize(bm25Scores);
        Map<Long, Double> normVec = minMaxNormalize(vectorScores);

        Set<Long> allIds = new LinkedHashSet<>();
        allIds.addAll(normBm25.keySet());
        allIds.addAll(normVec.keySet());

        Map<Long, Double> fused = new LinkedHashMap<>(allIds.size());
        for (Long id : allIds) {
            double b = normBm25.getOrDefault(id, 0.0);
            double v = normVec.getOrDefault(id, 0.0);
            fused.put(id, clampedAlpha * v + (1.0 - clampedAlpha) * b);
        }
        return fused;
    }

    private Map<Long, Double> minMaxNormalize(Map<Long, Double> scores) {
        Map<Long, Double> out = new LinkedHashMap<>();
        if (scores == null || scores.isEmpty()) {
            return out;
        }
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : scores.values()) {
            if (Double.isFinite(v)) {
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
        }
        if (!Double.isFinite(min) || !Double.isFinite(max)) {
            scores.keySet().forEach(k -> out.put(k, 0.0));
            return out;
        }
        double span = max - min;
        for (Map.Entry<Long, Double> entry : scores.entrySet()) {
            double v = Double.isFinite(entry.getValue()) ? entry.getValue() : 0.0;
            if (span <= 1e-12) {
                out.put(entry.getKey(), v > 0.0 ? 1.0 : 0.0);
            } else {
                out.put(entry.getKey(), (v - min) / span);
            }
        }
        return out;
    }
}
