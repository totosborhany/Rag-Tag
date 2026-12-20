package dev.totos.rag_hub.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.repository.ChatMessageRepository;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.service.ConversationService;
import dev.totos.rag_hub.service.JwtService;
import dev.totos.rag_hub.support.SharedTestContainers;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ConversationManagementIntegrationTest.DeterministicEmbeddingConfig.class)
@DisplayName("Conversation & Message Management Integration Tests (PostgreSQL + PgVector + Redis)")
class ConversationManagementIntegrationTest {

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        SharedTestContainers.registerPostgresProperties(registry);
        SharedTestContainers.registerRedisProperties(registry);
    }

    /**
     * Replaces external Gemini HTTP EmbeddingModel with a deterministic 768-dim vector generator
     * so real PgVectorStore SQL inserts and metadata-filter deletes run against PostgreSQL + pgvector.
     */
    @TestConfiguration
    static class DeterministicEmbeddingConfig {
        @Bean
        @Primary
        public EmbeddingModel embeddingModel() {
            return new AbstractEmbeddingModel() {
                private float[] fixedVector() {
                    float[] vector = new float[768];
                    vector[0] = 1.0f;
                    return vector;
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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private User userA;
    private User userB;
    private Cookie userACookie;
    private Cookie userBCookie;

    @BeforeEach
    void setUp() {
        // Clean PostgreSQL relational & vector tables
        chatMessageRepository.deleteAll();
        conversationRepository.deleteAll();
        userRepository.deleteAll();
        jdbcTemplate.execute("DELETE FROM vector_store");

        // Clean Redis (chat history + Bucket4j IP rate limit keys)
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();

        userA = userRepository.save(new User("alice_int", "alice_int@example.com", "hashedA"));
        userB = userRepository.save(new User("bob_int", "bob_int@example.com", "hashedB"));

        userACookie = new Cookie("accessToken", jwtService.generateAccessToken(userA.getId()));
        userBCookie = new Cookie("accessToken", jwtService.generateAccessToken(userB.getId()));
    }

    private void resetIpRateLimit() {
        redisTemplate.delete("rate_limit:ip:127.0.0.1");
    }

    private ChatMessage saveMessageWithTimestamp(Conversation conversation, MessageRole role,
                                                 String content, UUID parentId, Instant createdAt) {
        ChatMessage msg = new ChatMessage(role, content, null, conversation);
        msg.setParentMessageId(parentId);
        ChatMessage saved = chatMessageRepository.save(msg);
        jdbcTemplate.update(
                "UPDATE chat_messages SET created_at = ? WHERE id = ?",
                Timestamp.from(createdAt),
                saved.getId()
        );
        return chatMessageRepository.findById(saved.getId()).orElseThrow();
    }

    private void seedVectorCacheEntry(UUID userId, UUID conversationId, UUID userMessageId,
                                      String question, String answer) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("userId", userId.toString());
        metadata.put("type", "CACHE");
        metadata.put("answer", answer);
        metadata.put("sources", List.of("doc.pdf"));
        metadata.put("id", userMessageId.toString());
        metadata.put("conversationId", conversationId.toString());
        vectorStore.add(List.of(new Document(question, metadata)));
    }

    private int countVectorEntriesByConversation(UUID conversationId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'conversationId' = ?",
                Integer.class,
                conversationId.toString()
        );
        return count != null ? count : 0;
    }

    private int countVectorEntriesByMessageId(UUID messageId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'id' = ?",
                Integer.class,
                messageId.toString()
        );
        return count != null ? count : 0;
    }

    @Test
    @DisplayName("End-to-end CRUD and cross-user ownership isolation across User A and User B")
    void crudAndOwnershipIsolation_endToEnd() throws Exception {
        // 1. User A creates a conversation
        MvcResult createResult = mockMvc.perform(post("/api/v1/conversations")
                        .cookie(userACookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Alice Private Research\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.title").value("Alice Private Research"))
                .andReturn();

        UUID convId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asText());

        Conversation conv = conversationRepository.findById(convId).orElseThrow();
        ChatMessage msg = saveMessageWithTimestamp(
                conv, MessageRole.USER, "Alice secret prompt", null, Instant.parse("2026-06-01T10:00:00Z"));

        // 2. User A lists and views conversation
        mockMvc.perform(get("/api/v1/conversations").cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.conversations[0].id").value(convId.toString()));

        mockMvc.perform(get("/api/v1/conversations/{id}", convId).cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Alice Private Research"));

        // 3. User B cannot list, view, delete, read messages of, or delete messages of User A's conversation
        mockMvc.perform(get("/api/v1/conversations").cookie(userBCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.conversations").isEmpty());

        mockMvc.perform(get("/api/v1/conversations/{id}", convId).cookie(userBCookie))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/v1/conversations/{id}", convId).cookie(userBCookie))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId).cookie(userBCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));

        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, msg.getId())
                        .cookie(userBCookie))
                .andExpect(status().isNotFound());

        // 4. Nonexistent conversation IDs return 404 on GET and DELETE
        resetIpRateLimit();
        UUID missingConvId = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/conversations/{id}", missingConvId).cookie(userACookie))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/conversations/{id}", missingConvId).cookie(userACookie))
                .andExpect(status().isNotFound());

        // 5. Deleting a message via wrong conversation ID or nonexistent message ID returns 404 and preserves data
        Conversation secondConv = conversationRepository.save(new Conversation(userA, "Alice Second Thread"));
        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", secondConv.getId(), msg.getId())
                        .cookie(userACookie))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, UUID.randomUUID())
                        .cookie(userACookie))
                .andExpect(status().isNotFound());

        // 6. Verify User A retains full access and data is intact
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId).cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].content").value("Alice secret prompt"));
        assertThat(conversationRepository.findById(convId)).isPresent();
        assertThat(chatMessageRepository.findById(msg.getId())).isPresent();
    }

    @Test
    @DisplayName("End-to-end cursor pagination walkthrough verifies limits, hasNext, nextCursor, and exact DESC order")
    void cursorPagination_endToEndWalkthrough() throws Exception {
        Conversation conv = conversationRepository.save(new Conversation(userA, "Pagination Thread"));
        Conversation emptyConv = conversationRepository.save(new Conversation(userA, "Empty Thread"));
        Instant base = Instant.parse("2026-06-01T10:00:00Z");

        List<UUID> chronologicalIds = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            ChatMessage m = saveMessageWithTimestamp(
                    conv,
                    i % 2 == 1 ? MessageRole.USER : MessageRole.ASSISTANT,
                    "Msg-" + i,
                    null,
                    base.plusSeconds(i * 10L)
            );
            chronologicalIds.add(m.getId());
        }

        // Boundary validation: limit=0 and limit=101 rejected
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conv.getId())
                        .param("limit", "0")
                        .cookie(userACookie))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conv.getId())
                        .param("limit", "101")
                        .cookie(userACookie))
                .andExpect(status().isBadRequest());

        // Boundary validation: limit=1 returns 1 newest message with hasNext=true
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conv.getId())
                        .param("limit", "1")
                        .cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].content").value("Msg-7"))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());

        // Boundary validation: limit=100 returns all 7 with hasNext=false
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", conv.getId())
                        .param("limit", "100")
                        .cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(7))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        // Empty conversation
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", emptyConv.getId())
                        .cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));

        resetIpRateLimit();

        // Full multi-page traversal with limit=3 across 7 messages (3 + 3 + 1)
        List<UUID> collectedIds = new ArrayList<>();
        String cursor = null;
        int pageCount = 0;

        while (true) {
            var req = get("/api/v1/conversations/{id}/messages", conv.getId())
                    .param("limit", "3")
                    .cookie(userACookie);
            if (cursor != null) {
                req = req.param("cursor", cursor);
            }
            MvcResult res = mockMvc.perform(req).andExpect(status().isOk()).andReturn();
            JsonNode body = objectMapper.readTree(res.getResponse().getContentAsString());
            pageCount++;

            for (JsonNode msgNode : body.get("messages")) {
                collectedIds.add(UUID.fromString(msgNode.get("id").asText()));
            }

            boolean hasNext = body.get("hasNext").asBoolean();
            if (!hasNext) {
                assertThat(body.get("nextCursor").isNull()).isTrue();
                break;
            }
            cursor = body.get("nextCursor").asText();
        }

        assertThat(pageCount).isEqualTo(3);
        assertThat(collectedIds).containsExactlyElementsOf(chronologicalIds.reversed());

        // Exact page boundary (5 messages with limit=5 => hasNext=false, nextCursor=null)
        resetIpRateLimit();
        Conversation exactFiveConv = conversationRepository.save(new Conversation(userA, "Exact Five"));
        for (int i = 1; i <= 5; i++) {
            saveMessageWithTimestamp(exactFiveConv, MessageRole.USER, "Exact-" + i, null, base.plusSeconds(i));
        }
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", exactFiveConv.getId())
                        .param("limit", "5")
                        .cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(5))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        // Cursor earlier than all messages returns empty page
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", exactFiveConv.getId())
                        .param("cursor", base.minusSeconds(60).toString())
                        .param("limit", "5")
                        .cookie(userACookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("Destructive Flow 1: DELETE conversation removes PostgreSQL messages, Redis history, and PgVector cache while preserving other conversations")
    void deleteConversation_cleansUpPostgresRedisAndPgVector() throws Exception {
        Conversation targetConv = conversationRepository.save(new Conversation(userA, "Target Conv"));
        Conversation otherConv = conversationRepository.save(new Conversation(userA, "Other Conv"));
        Instant t = Instant.parse("2026-06-01T10:00:00Z");

        ChatMessage targetUserMsg = saveMessageWithTimestamp(targetConv, MessageRole.USER, "Target Q", null, t);
        ChatMessage targetAssistantMsg = saveMessageWithTimestamp(
                targetConv, MessageRole.ASSISTANT, "Target A", targetUserMsg.getId(), t.plusSeconds(1));

        ChatMessage otherUserMsg = saveMessageWithTimestamp(otherConv, MessageRole.USER, "Other Q", null, t.plusSeconds(2));
        ChatMessage otherAssistantMsg = saveMessageWithTimestamp(
                otherConv, MessageRole.ASSISTANT, "Other A", otherUserMsg.getId(), t.plusSeconds(3));

        // Seed real Redis chat history for both conversations
        String targetRedisKey = "chat:history:" + targetConv.getId();
        String otherRedisKey = "chat:history:" + otherConv.getId();
        redisTemplate.opsForList().rightPushAll(targetRedisKey, "User: Target Q", "Assistant: Target A");
        redisTemplate.opsForList().rightPushAll(otherRedisKey, "User: Other Q", "Assistant: Other A");

        // Seed real PgVector semantic cache entries for both conversations
        seedVectorCacheEntry(userA.getId(), targetConv.getId(), targetUserMsg.getId(), "Target Q", "Target A");
        seedVectorCacheEntry(userA.getId(), otherConv.getId(), otherUserMsg.getId(), "Other Q", "Other A");

        assertThat(countVectorEntriesByConversation(targetConv.getId())).isEqualTo(1);
        assertThat(countVectorEntriesByConversation(otherConv.getId())).isEqualTo(1);
        assertThat(redisTemplate.hasKey(targetRedisKey)).isTrue();

        // Execute DELETE conversation
        mockMvc.perform(delete("/api/v1/conversations/{id}", targetConv.getId())
                        .cookie(userACookie))
                .andExpect(status().isNoContent());

        // Verify target conversation deleted across PostgreSQL, Redis, and PgVector
        assertThat(conversationRepository.findById(targetConv.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(targetUserMsg.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(targetAssistantMsg.getId())).isEmpty();
        assertThat(redisTemplate.hasKey(targetRedisKey)).isFalse();
        assertThat(countVectorEntriesByConversation(targetConv.getId())).isZero();

        // Verify unrelated conversation remains completely untouched
        assertThat(conversationRepository.findById(otherConv.getId())).isPresent();
        assertThat(chatMessageRepository.findById(otherUserMsg.getId())).isPresent();
        assertThat(chatMessageRepository.findById(otherAssistantMsg.getId())).isPresent();
        assertThat(redisTemplate.opsForList().range(otherRedisKey, 0, -1))
                .containsExactly("User: Other Q", "Assistant: Other A");
        assertThat(countVectorEntriesByConversation(otherConv.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("Destructive Flow 2: DELETE USER message cascades to paired ASSISTANT, cleans Redis list entries, and removes PgVector cache")
    void deleteUserMessage_cascadesAssistantAndCleansRedisAndPgVector() throws Exception {
        Conversation conv = conversationRepository.save(new Conversation(userA, "Message Delete Conv"));
        Instant t = Instant.parse("2026-06-01T10:00:00Z");

        // Pair 1 (target for deletion, includes multiline content to verify sanitization)
        ChatMessage userMsg1 = saveMessageWithTimestamp(
                conv, MessageRole.USER, "What is RAG?\nExplain", null, t);
        ChatMessage assistantMsg1 = saveMessageWithTimestamp(
                conv, MessageRole.ASSISTANT, "RAG combines\r\nretrieval and generation", userMsg1.getId(), t.plusSeconds(1));

        // Pair 2 (unrelated, must remain intact)
        ChatMessage userMsg2 = saveMessageWithTimestamp(
                conv, MessageRole.USER, "Keep this question", null, t.plusSeconds(2));
        ChatMessage assistantMsg2 = saveMessageWithTimestamp(
                conv, MessageRole.ASSISTANT, "Keep this answer", userMsg2.getId(), t.plusSeconds(3));

        String redisKey = "chat:history:" + conv.getId();
        redisTemplate.opsForList().rightPushAll(
                redisKey,
                "User: What is RAG? Explain",
                "Assistant: RAG combines  retrieval and generation",
                "User: Keep this question",
                "Assistant: Keep this answer"
        );

        seedVectorCacheEntry(userA.getId(), conv.getId(), userMsg1.getId(), "What is RAG?\nExplain", "RAG combines");
        seedVectorCacheEntry(userA.getId(), conv.getId(), userMsg2.getId(), "Keep this question", "Keep this answer");

        assertThat(countVectorEntriesByMessageId(userMsg1.getId())).isEqualTo(1);
        assertThat(countVectorEntriesByMessageId(userMsg2.getId())).isEqualTo(1);

        // Execute DELETE USER message
        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", conv.getId(), userMsg1.getId())
                        .cookie(userACookie))
                .andExpect(status().isNoContent());

        // Verify Pair 1 deleted from PostgreSQL while Pair 2 intact
        assertThat(chatMessageRepository.findById(userMsg1.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(assistantMsg1.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(userMsg2.getId())).isPresent();
        assertThat(chatMessageRepository.findById(assistantMsg2.getId())).isPresent();

        // Verify Redis history removed Pair 1 entries and preserved Pair 2 entries
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1))
                .containsExactly("User: Keep this question", "Assistant: Keep this answer");

        // Verify PgVector cache removed Pair 1 entry and preserved Pair 2 entry
        assertThat(countVectorEntriesByMessageId(userMsg1.getId())).isZero();
        assertThat(countVectorEntriesByMessageId(userMsg2.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("Destructive Flow 2b: DELETE USER message without paired ASSISTANT reply succeeds and cleans up")
    void deleteOrphanUserMessage_withoutPairedAssistant_succeedsAndCleansUp() throws Exception {
        Conversation conv = conversationRepository.save(new Conversation(userA, "Orphan Msg Conv"));
        ChatMessage orphanUserMsg = saveMessageWithTimestamp(
                conv, MessageRole.USER, "Unanswered prompt", null, Instant.parse("2026-06-01T10:00:00Z"));

        String redisKey = "chat:history:" + conv.getId();
        redisTemplate.opsForList().rightPush(redisKey, "User: Unanswered prompt");
        seedVectorCacheEntry(userA.getId(), conv.getId(), orphanUserMsg.getId(), "Unanswered prompt", "");

        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", conv.getId(), orphanUserMsg.getId())
                        .cookie(userACookie))
                .andExpect(status().isNoContent());

        assertThat(chatMessageRepository.findById(orphanUserMsg.getId())).isEmpty();
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1)).isEmpty();
        assertThat(countVectorEntriesByMessageId(orphanUserMsg.getId())).isZero();
    }

    @Test
    @DisplayName("Destructive Flow 3: DELETE ASSISTANT message returns 403 Forbidden and leaves PostgreSQL, Redis, and PgVector completely untouched")
    void deleteAssistantMessage_forbiddenWithZeroSideEffects() throws Exception {
        Conversation conv = conversationRepository.save(new Conversation(userA, "Protected Answer Conv"));
        Instant t = Instant.parse("2026-06-01T10:00:00Z");

        ChatMessage userMsg = saveMessageWithTimestamp(conv, MessageRole.USER, "My question", null, t);
        ChatMessage assistantMsg = saveMessageWithTimestamp(
                conv, MessageRole.ASSISTANT, "Protected AI reply", userMsg.getId(), t.plusSeconds(1));

        String redisKey = "chat:history:" + conv.getId();
        redisTemplate.opsForList().rightPushAll(redisKey, "User: My question", "Assistant: Protected AI reply");
        seedVectorCacheEntry(userA.getId(), conv.getId(), userMsg.getId(), "My question", "Protected AI reply");

        // Attempt direct deletion of ASSISTANT message
        mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", conv.getId(), assistantMsg.getId())
                        .cookie(userACookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Sorry you cant delete an answer"));

        // Verify zero mutations in PostgreSQL, Redis, and PgVector
        assertThat(chatMessageRepository.findById(assistantMsg.getId())).isPresent();
        assertThat(chatMessageRepository.findById(userMsg.getId())).isPresent();
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1))
                .containsExactly("User: My question", "Assistant: Protected AI reply");
        assertThat(countVectorEntriesByMessageId(userMsg.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("Transaction rollback prevents afterCommit Redis and PgVector cleanup from executing")
    void deleteConversation_whenTransactionRollsBack_doesNotTouchRedisOrPgVector() {
        Conversation conv = conversationRepository.save(new Conversation(userA, "Rollback Conv"));
        ChatMessage userMsg = saveMessageWithTimestamp(
                conv, MessageRole.USER, "Rollback Q", null, Instant.parse("2026-06-01T10:00:00Z"));

        String redisKey = "chat:history:" + conv.getId();
        redisTemplate.opsForList().rightPush(redisKey, "User: Rollback Q");
        seedVectorCacheEntry(userA.getId(), conv.getId(), userMsg.getId(), "Rollback Q", "Rollback A");

        // Force rollback around service call
        transactionTemplate.executeWithoutResult(status -> {
            conversationService.deleteConversation(userA.getId(), conv.getId());
            status.setRollbackOnly();
        });

        // Everything must remain intact after rollback
        assertThat(conversationRepository.findById(conv.getId())).isPresent();
        assertThat(chatMessageRepository.findById(userMsg.getId())).isPresent();
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1)).containsExactly("User: Rollback Q");
        assertThat(countVectorEntriesByConversation(conv.getId())).isEqualTo(1);
    }
}
