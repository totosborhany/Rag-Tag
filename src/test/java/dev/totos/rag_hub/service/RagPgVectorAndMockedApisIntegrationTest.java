package dev.totos.rag_hub.service;

import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.DocumentStatus;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.repository.ChatMessageRepository;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.support.AbstractIntegrationTest;
import dev.totos.rag_hub.utils.RedisUtil;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

class RagPgVectorAndMockedApisIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private DocumentService documentService;

    @Autowired
    private ChatService chatService;

    @Autowired
    private authService authService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private RedisUtil redisUtil;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User newUser(String prefix) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(new User(prefix + "_" + id, prefix + "_" + id + "@rag.local", passwordEncoder.encode("ValidPass1!")));
    }

    private List<Document> searchUserNormalVectors(UUID userId, String query) {
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        return vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query)
                        .topK(10)
                        .similarityThresholdAll()
                        .filterExpression(b.and(b.eq("userId", userId.toString()), b.eq("type", "NORMAL")).build())
                        .build()
        );
    }

    private List<Document> searchUserCacheVectors(UUID userId, String query) {
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        return vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query)
                        .topK(5)
                        .similarityThreshold(0.93)
                        .filterExpression(b.and(b.eq("userId", userId.toString()), b.eq("type", "CACHE")).build())
                        .build()
        );
    }

    @Test
    void documentService_persistsVectorsInPgVectorAndDeletesScopedToUser() throws Exception {
        User userA = newUser("vec_a");
        User userB = newUser("vec_b");
        String content = ("PgVector hybrid retrieval test document with deterministic embeddings. ").repeat(12);

        MockMultipartFile fileA = new MockMultipartFile("file", "shared_name.txt", "text/plain", content.getBytes(StandardCharsets.UTF_8));
        MockMultipartFile fileB = new MockMultipartFile("file", "shared_name.txt", "text/plain", content.getBytes(StandardCharsets.UTF_8));

        List<dev.totos.rag_hub.entity.Document> savedA = documentService.ingestFile(userA.getId(), List.of(fileA));
        List<dev.totos.rag_hub.entity.Document> savedB = documentService.ingestFile(userB.getId(), List.of(fileB));

        assertThat(savedA).hasSize(1);
        assertThat(savedA.get(0).getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(searchUserNormalVectors(userA.getId(), "PgVector hybrid retrieval")).isNotEmpty();
        assertThat(searchUserNormalVectors(userB.getId(), "PgVector hybrid retrieval")).isNotEmpty();

        // Deleting userA's document removes userA's vectors while preserving userB's vectors
        documentService.findMyDocumentAndDelete(userA.getId(), savedA.get(0).getId());
        assertThat(searchUserNormalVectors(userA.getId(), "PgVector hybrid retrieval")).isEmpty();
        assertThat(searchUserNormalVectors(userB.getId(), "PgVector hybrid retrieval")).isNotEmpty();

        documentService.findMyDocumentAndDelete(userB.getId(), savedB.get(0).getId());
    }

    @Test
    void chatService_streamsMockedLlmPersistsMessagesUpdatesQuotaHistoryAndHitsSemanticCache() throws Exception {
        User user = newUser("rag_chat");
        Conversation conv = conversationRepository.save(new Conversation(user, "Mocked LLM Session"));

        String docText = ("Quantum vector indexing accelerates RAG Hub retrieval pipelines significantly. ").repeat(12);
        MockMultipartFile doc = new MockMultipartFile("file", "quantum.txt", "text/plain", docText.getBytes(StandardCharsets.UTF_8));
        documentService.ingestFile(user.getId(), List.of(doc));

        String sseResponse = ""
                + "data: {\"choices\":[{\"delta\":{\"content\":\"Quantum indexing \"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"speeds up retrieval.\"}}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":8,\"total_tokens\":20}}\n\n"
                + "data: [DONE]\n\n";

        MOCK_LLM_SERVER.enqueue(
                new MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/event-stream")
                        .setBody(sseResponse)
        );

        int requestsBefore = MOCK_LLM_SERVER.getRequestCount();
        String query = "How does quantum vector indexing help RAG Hub retrieval?";

        // 1. Cache miss -> invokes MockWebServer SSE stream
        StepVerifier.create(chatService.processIntialMessage(user.getId(), query, conv.getId()))
                .assertNext(ev -> assertThat(ev.event()).isEqualTo("sources"))
                .assertNext(ev -> {
                    assertThat(ev.event()).isEqualTo("delta");
                    assertThat(ev.data()).isEqualTo("Quantum indexing ");
                })
                .assertNext(ev -> {
                    assertThat(ev.event()).isEqualTo("delta");
                    assertThat(ev.data()).isEqualTo("speeds up retrieval.");
                })
                .verifyComplete();

        assertThat(MOCK_LLM_SERVER.getRequestCount()).isEqualTo(requestsBefore + 1);

        // Verify persisted DB messages & Redis chat history & token usage quota
        List<ChatMessage> dbMessages = chatMessageRepository.findByConversationIdAndUserId(
                conv.getId(), user.getId(), PageRequest.of(0, 10)
        );
        assertThat(dbMessages).hasSize(2);
        assertThat(dbMessages.get(0).getRole()).isEqualTo(MessageRole.ASSISTANT);
        assertThat(dbMessages.get(0).getContent()).isEqualTo("Quantum indexing speeds up retrieval.");
        assertThat(dbMessages.get(1).getRole()).isEqualTo(MessageRole.USER);
        assertThat(dbMessages.get(0).getParentMessageId()).isEqualTo(dbMessages.get(1).getId());

        List<String> redisHistory = redisTemplate.opsForList().range("chat:history:" + conv.getId(), 0, -1);
        assertThat(redisHistory).containsExactly(
                "User: " + query,
                "Assistant: Quantum indexing speeds up retrieval."
        );
        assertThat(redisTemplate.opsForValue().get("USER:USAGE:" + user.getId())).isEqualTo("20");

        // Wait up to 5s for @Async SaveToCacheUtil to write the CACHE vector into PgVector
        List<Document> cacheVectors = List.of();
        for (int i = 0; i < 50; i++) {
            cacheVectors = searchUserCacheVectors(user.getId(), query);
            if (!cacheVectors.isEmpty()) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(cacheVectors).isNotEmpty();

        // 2. Semantic cache hit -> bypasses MockWebServer (request count unchanged)
        List<ServerSentEvent<Object>> cachedEvents = chatService
                .processIntialMessage(user.getId(), query, conv.getId())
                .collectList()
                .block();

        assertThat(MOCK_LLM_SERVER.getRequestCount()).isEqualTo(requestsBefore + 1);
        assertThat(cachedEvents).isNotNull();
        assertThat(cachedEvents).extracting(ServerSentEvent::event).containsExactly("sources", "delta");
        assertThat(cachedEvents.get(1).data()).isEqualTo("Quantum indexing speeds up retrieval.");

        // 3. Delete cached answers clears PgVector CACHE entries
        chatService.deleteMycachedAnswers(user.getId());
        assertThat(searchUserCacheVectors(user.getId(), query)).isEmpty();
    }

    @Test
    void forgotAndResetPassword_usesMockedSmtpAndUpdatesPasswordHashInPostgres() {
        User user = newUser("smtp_reset");
        String oldHash = user.getPasswordHash();

        authService.processForgotPassword(user.getEmail());

        ArgumentCaptor<SimpleMailMessage> mailCaptor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(javaMailSender, atLeastOnce()).send(mailCaptor.capture());

        SimpleMailMessage sent = mailCaptor.getAllValues().stream()
                .filter(m -> m.getTo() != null && List.of(m.getTo()).contains(user.getEmail()))
                .findFirst()
                .orElseThrow();

        assertThat(sent.getText()).contains("token=");
        String token = sent.getText().substring(sent.getText().indexOf("token=") + "token=".length()).trim();
        assertThat(redisUtil.getResetTokenFromredis(token)).isEqualTo(user.getId().toString());

        authService.processResetPassword(token, "BrandNew1!", "BrandNew1!");

        User updated = userRepository.findById(user.getId()).orElseThrow();
        assertThat(updated.getPasswordHash()).isNotEqualTo(oldHash);
        assertThat(passwordEncoder.matches("BrandNew1!", updated.getPasswordHash())).isTrue();
        assertThat(redisUtil.getResetTokenFromredis(token)).isNull();
    }
}
