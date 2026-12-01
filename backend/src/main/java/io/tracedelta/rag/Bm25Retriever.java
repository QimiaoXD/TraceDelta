package io.tracedelta.rag;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Standard Okapi BM25 retriever (k1=1.5, b=0.75) over ChineseBigramTokenizer terms.
 */
@Component
public class Bm25Retriever {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final ChineseBigramTokenizer tokenizer;

    public Bm25Retriever(ChineseBigramTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    public Map<Long, Double> scoreAll(String query, List<RagChunkEntity> chunks) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        if (chunks == null || chunks.isEmpty()) {
            return scores;
        }
        List<String> queryTerms = tokenizer.tokenize(query);
        if (queryTerms.isEmpty()) {
            for (RagChunkEntity c : chunks) {
                scores.put(c.getId(), 0.0);
            }
            return scores;
        }

        int docCount = chunks.size();
        Map<Long, Map<String, Integer>> docTermFreqs = new HashMap<>(docCount);
        Map<Long, Integer> docLengths = new HashMap<>(docCount);
        Map<String, Integer> docFreq = new HashMap<>();
        long totalLen = 0L;

        for (RagChunkEntity c : chunks) {
            String fullText = (c.getTitle() == null ? "" : c.getTitle() + " ") + (c.getContent() == null ? "" : c.getContent());
            List<String> terms = tokenizer.tokenize(fullText);
            docLengths.put(c.getId(), terms.size());
            totalLen += terms.size();

            Map<String, Integer> tf = new HashMap<>();
            Set<String> seen = new HashSet<>();
            for (String t : terms) {
                tf.merge(t, 1, Integer::sum);
                if (seen.add(t)) {
                    docFreq.merge(t, 1, Integer::sum);
                }
            }
            docTermFreqs.put(c.getId(), tf);
        }

        double avgDl = totalLen == 0L ? 1.0 : (double) totalLen / docCount;
        Set<String> uniqueQueryTerms = new HashSet<>(queryTerms);

        for (RagChunkEntity c : chunks) {
            Map<String, Integer> tfMap = docTermFreqs.get(c.getId());
            int dl = docLengths.getOrDefault(c.getId(), 0);
            double score = 0.0;
            for (String term : uniqueQueryTerms) {
                int tf = tfMap.getOrDefault(term, 0);
                if (tf == 0) {
                    continue;
                }
                int df = docFreq.getOrDefault(term, 0);
                double idf = Math.log(1.0 + (docCount - df + 0.5) / (df + 0.5));
                double denom = tf + K1 * (1.0 - B + B * (dl / avgDl));
                score += idf * ((tf * (K1 + 1.0)) / denom);
            }
            scores.put(c.getId(), score);
        }
        return scores;
    }
}
