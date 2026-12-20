package dev.totos.rag_hub.integration;

import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.service.ChatService;
import dev.totos.rag_hub.service.JwtService;
import dev.totos.rag_hub.support.SharedTestContainers;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.AbstractEmbeddingModel;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RateLimitingAndErrorHandlingIntegrationTest.StubEmbeddingConfig.class)
@DisplayName("Rate Limiting, Cache Clear & Error Handling Integration Tests (Redis + PostgreSQL + PgVector)")
class RateLimitingAndErrorHandlingIntegrationTest {

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        SharedTestContainers.registerPostgresProperties(registry);
        SharedTestContainers.registerRedisProperties(registry);
    }

    @TestConfiguration
    static class StubEmbeddingConfig {
        @Bean
        @Primary
        public EmbeddingModel embeddingModel() {
            return new AbstractEmbeddingModel() {
                private float[] fixedVector() {
                    float[] v = new float[768];
                    v[0] = 1.0f;
                    return v;
                }

                @Override
                public float[] embed(Document document) {
                    return fixedVector();
                }

                @Override
                public EmbeddingResponse call(EmbeddingRequest request) {
                    List<Embedding> embeddings = new ArrayList<>();
                    for (int i = 0; i < request.getInstructions().size(); i++) {
                        embeddings.add(new Embedding(fixedVector(), i));
                    }
                    return new EmbeddingResponse(embeddings);
                }
            };
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ChatService chatService;
    @Autowired private RateLimiterRegistry rateLimiterRegistry;
    @Autowired private RedisTemplate<String, String> redisTemplate;
    @Autowired private VectorStore vectorStore;
    @Autowired private JdbcTemplate jdbcTemplate;

    private User user;
    private Cookie authCookie;

    @BeforeEach
    void setUp() {
        conversationRepository.deleteAll();
        userRepository.deleteAll();
        jdbcTemplate.execute("DELETE FROM vector_store");
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();

        user = userRepository.save(new User("ratelimit_user", "ratelimit@example.com", "hashed"));
        authCookie = new Cookie("accessToken", jwtService.generateAccessToken(user.getId()));
    }

    @Test
    @DisplayName("Bucket4j per-IP rate limit allows 10 requests/min with decrementing header and rejects 11th with 429 while isolating other IPs")
    void bucket4jPerIpRateLimiting_realRedis() throws Exception {
        String ipA = "198.51.100.10";
        String ipB = "198.51.100.11";

        for (int i = 0; i < 10; i++) {
            int expectedRemaining = 9 - i;
            mockMvc.perform(get("/api/v1/conversations")
                            .cookie(authCookie)
                            .with(req -> {
                                req.setRemoteAddr(ipA);
                                return req;
                            }))
                    .andExpect(status().isOk())
                    .andExpect(header().string("X-Rate-Limit-Remaining", String.valueOf(expectedRemaining)));
        }

        // 11th request from ipA must be rejected with HTTP 429
        mockMvc.perform(get("/api/v1/conversations")
                        .cookie(authCookie)
                        .with(req -> {
                            req.setRemoteAddr(ipA);
                            return req;
                        }))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("X-Rate-Limit-Retry-After-Seconds"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("IP rate limit exceeded")));

        // Different IP remains completely unaffected
        mockMvc.perform(get("/api/v1/conversations")
                        .cookie(authCookie)
                        .with(req -> {
                            req.setRemoteAddr(ipB);
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Rate-Limit-Remaining", "9"));
    }

    @Test
    @DisplayName("Resilience4j ragLlmLimiter permits 5 queries/60s and triggers 429 fallback on 6th query")
    void resilience4jRagLlmLimiter_triggers429FallbackOnSixthCall() {
        RateLimiter limiter = rateLimiterRegistry.rateLimiter("ragLlmLimiter");
        assertThat(limiter.getRateLimiterConfig().getLimitForPeriod()).isEqualTo(5);
        assertThat(limiter.getRateLimiterConfig().getLimitRefreshPeriod()).isEqualTo(Duration.ofSeconds(60));

        UUID missingConvId = UUID.randomUUID();
        // First 5 calls acquire permits and reach ChatService (failing with 404 for nonexistent conversation, NOT 429)
        for (int i = 0; i < 5; i++) {
            StepVerifier.create(chatService.processIntialMessage(user.getId(), "Prompt " + i, missingConvId))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    })
                    .verify();
        }

        // 6th call within 60s hits Resilience4j fallback -> 429 Too Many Requests
        StepVerifier.create(chatService.processIntialMessage(user.getId(), "Prompt 6", missingConvId))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(ApiException.class);
                    assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(ex.getMessage()).contains("sending queries too fast");
                })
                .verify();
    }

    @Test
    @DisplayName("DELETE /api/v1/conversations/cache clears only user's CACHE vectors in PgVector while keeping NORMAL document vectors")
    void deleteCachedAnswersEndpoint_clearsOnlyCacheVectors() throws Exception {
        Map<String, Object> cacheMeta = new HashMap<>();
        cacheMeta.put("userId", user.getId().toString());
        cacheMeta.put("type", "CACHE");
        cacheMeta.put("answer", "cached");
        cacheMeta.put("sources", List.of("doc.pdf"));

        Map<String, Object> docMeta = new HashMap<>();
        docMeta.put("userId", user.getId().toString());
        docMeta.put("type", "NORMAL");
        docMeta.put("fileName", "doc.pdf");

        vectorStore.add(List.of(
                new Document("Cached question", cacheMeta),
                new Document("Indexed document chunk", docMeta)
        ));

        mockMvc.perform(delete("/api/v1/conversations/cache")
                        .cookie(authCookie)
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.20");
                            return req;
                        }))
                .andExpect(status().isNoContent());

        Integer cacheCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'userId' = ? AND metadata->>'type' = 'CACHE'",
                Integer.class, user.getId().toString());
        Integer normalCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'userId' = ? AND metadata->>'type' = 'NORMAL'",
                Integer.class, user.getId().toString());

        assertThat(cacheCount).isZero();
        assertThat(normalCount).isEqualTo(1);
    }

    @Test
    @DisplayName("GlobalExceptionHandler returns structured 400 JSON for malformed JSON and validation field maps end-to-end")
    void globalExceptionHandler_endToEndStructuredErrors() throws Exception {
        mockMvc.perform(post("/api/v1/conversations")
                        .cookie(authCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{malformed-json")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.30");
                            return req;
                        }))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Required request body is missing or malformed JSON"));

        mockMvc.perform(post("/api/v1/conversations")
                        .cookie(authCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"\"}")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.31");
                            return req;
                        }))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors.title").value("title is required"));
    }
}
