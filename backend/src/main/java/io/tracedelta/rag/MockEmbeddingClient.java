package io.tracedelta.rag;

import io.tracedelta.provider.ProviderConfigEntity;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Deterministic, zero-cost signed feature-hashing embedding client (128-dim L2-normalized)
 * over Chinese character bigrams/unigrams and ASCII terms for Mock demonstrations & tests.
 */
@Component
public class MockEmbeddingClient implements EmbeddingClient {

    public static final int VECTOR_DIM = 128;

    private final ChineseBigramTokenizer tokenizer;

    public MockEmbeddingClient(ChineseBigramTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    public float[] embed(String text) {
        float[] vec = new float[VECTOR_DIM];
        List<String> features = tokenizer.extractUnigramsAndBigrams(text);
        if (features.isEmpty()) {
            return vec;
        }
        for (String feat : features) {
            byte[] digest = sha256(feat);
            int idx1 = Math.floorMod(ByteBuffer.wrap(digest, 0, 4).getInt(), VECTOR_DIM);
            float sign1 = (digest[4] & 1) == 0 ? 1.0f : -1.0f;
            float weight = feat.length() >= 2 ? 1.5f : 0.7f;
            vec[idx1] += sign1 * weight;

            int idx2 = Math.floorMod(ByteBuffer.wrap(digest, 8, 4).getInt(), VECTOR_DIM);
            float sign2 = (digest[12] & 1) == 0 ? 1.0f : -1.0f;
            vec[idx2] += sign2 * (weight * 0.5f);
        }
        l2Normalize(vec);
        return vec;
    }

    @Override
    public List<float[]> embedBatch(
            ProviderConfigEntity provider,
            String apiKeyPlain,
            String model,
            List<String> texts,
            Duration timeout) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (String text : texts) {
            out.add(embed(text));
        }
        return out;
    }

    private static void l2Normalize(float[] vec) {
        double sumSq = 0.0;
        for (float v : vec) {
            sumSq += (double) v * v;
        }
        if (sumSq <= 0.0) {
            return;
        }
        float norm = (float) Math.sqrt(sumSq);
        for (int i = 0; i < vec.length; i++) {
            vec[i] = vec[i] / norm;
        }
    }

    private static byte[] sha256(String input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
