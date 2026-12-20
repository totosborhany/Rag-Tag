package dev.totos.rag_hub.support;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.AbstractEmbeddingModel;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Replaces the live Gemini HTTP EmbeddingModel during integration tests with a
 * deterministic 768-dimension unit-vector model so PgVectorStore executes real
 * PostgreSQL vector writes, cosine similarity searches, and metadata deletes
 * without external network calls.
 */
@TestConfiguration
public class DeterministicEmbeddingTestConfig {

    public static final int DIMENSIONS = 768;

    @Bean
    public static BeanPostProcessor deterministicEmbeddingBeanPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof EmbeddingModel && !(bean instanceof DeterministicEmbeddingModel)) {
                    return new DeterministicEmbeddingModel();
                }
                return bean;
            }
        };
    }

    public static class DeterministicEmbeddingModel extends AbstractEmbeddingModel {

        @Override
        public int dimensions() {
            return DIMENSIONS;
        }

        @Override
        public float[] embed(Document document) {
            return embedText(document.getFormattedContent());
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<String> instructions = request.getInstructions();
            List<Embedding> embeddings = new ArrayList<>(instructions.size());
            for (int i = 0; i < instructions.size(); i++) {
                embeddings.add(new Embedding(embedText(instructions.get(i)), i));
            }
            return new EmbeddingResponse(embeddings);
        }

        public static float[] embedText(String text) {
            float[] vector = new float[DIMENSIONS];
            String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT).trim();

            // Bag-of-tokens projection so semantically overlapping texts have positive cosine similarity
            String[] tokens = normalized.split("[^a-z0-9]+");
            boolean hasTokens = false;
            for (String token : tokens) {
                if (token.isEmpty()) {
                    continue;
                }
                hasTokens = true;
                int bucket = Math.floorMod(token.hashCode(), DIMENSIONS);
                vector[bucket] += 1.0f;
            }

            if (!hasTokens) {
                try {
                    byte[] digest = MessageDigest.getInstance("SHA-256")
                            .digest(normalized.getBytes(StandardCharsets.UTF_8));
                    for (int i = 0; i < digest.length; i++) {
                        vector[i] = (digest[i] & 0xFF) / 255.0f;
                    }
                } catch (NoSuchAlgorithmException e) {
                    vector[0] = 1.0f;
                }
            }

            double norm = 0.0;
            for (float v : vector) {
                norm += v * v;
            }
            norm = Math.sqrt(norm);
            if (norm > 0.0) {
                for (int i = 0; i < DIMENSIONS; i++) {
                    vector[i] = (float) (vector[i] / norm);
                }
            } else {
                vector[0] = 1.0f;
            }
            return vector;
        }
    }
}
