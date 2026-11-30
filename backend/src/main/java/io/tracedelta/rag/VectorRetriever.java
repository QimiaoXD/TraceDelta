package io.tracedelta.rag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class VectorRetriever {

    public double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA <= 0.0 || normB <= 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public Map<Long, Double> scoreAll(float[] queryVector, List<RagChunkEntity> chunks, Map<Long, float[]> chunkVectors) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        if (chunks == null || chunks.isEmpty()) {
            return scores;
        }
        for (RagChunkEntity c : chunks) {
            float[] vec = chunkVectors.get(c.getId());
            scores.put(c.getId(), cosineSimilarity(queryVector, vec));
        }
        return scores;
    }
}
