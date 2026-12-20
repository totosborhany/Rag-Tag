package dev.totos.rag_hub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.totos.rag_hub.config.AiWbClient;
import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.ChatMessageRepository;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.utils.SaveToCacheUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.data.redis.core.ReactiveListOperations;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("ChatService - Semantic Cache, SSE Streaming, History Trimming & Quota (Req 19-22, 24)")
class ChatServiceTest {

    @Mock private AiWbClient aiWebClient;
    @Mock private VectorStore vectorStore;
    @Mock private ChatClient.Builder chatClientBuilder;
    @Mock private ChatClient chatClient;
    @Mock private ConversationRepository conversationRepository;
    @Mock private ChatMessageRepository chatMessageRepository;
    @Mock private SaveToCacheUtil saveToCacheUtil;
    @Mock private ReactiveRedisTemplate<String, String> redisTemplate;
    @Mock private ReactiveListOperations<String, String> listOps;
    @Mock private TokenUsageLimitQuota tokenUsageLimitQuota;

    private ChatService chatService;
    private HttpServer mockLlmServer;

    private UUID userId;
    private UUID conversationId;
    private Conversation conversation;
    private String redisKey;

    @BeforeEach
    void setUp() throws IOException {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        lenient().when(redisTemplate.opsForList()).thenReturn(listOps);

        chatService = new ChatService(
                aiWebClient,
                new ObjectMapper(),
                vectorStore,
                chatClientBuilder,
                conversationRepository,
                chatMessageRepository,
                saveToCacheUtil,
                redisTemplate,
                tokenUsageLimitQuota
        );
        ReflectionTestUtils.setField(chatService, "myModel", "gemini-test-model");

        userId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        User owner = new User("ahmed", "ahmed@example.com", "hash");
        owner.setId(userId);
        conversation = new Conversation(owner, "RAG Thread");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        redisKey = "chat:history:" + conversationId;

        mockLlmServer = HttpServer.create(new InetSocketAddress(0), 0);
        int port = mockLlmServer.getAddress().getPort();
        lenient().when(aiWebClient.webClient())
                .thenReturn(WebClient.builder().baseUrl("http://localhost:" + port).build());
    }

    @AfterEach
    void tearDown() {
        if (mockLlmServer != null) {
            mockLlmServer.stop(0);
        }
    }

    private void stubRedisHistoryWriteSuccess() {
        when(listOps.rightPush(eq(redisKey), anyString())).thenReturn(Mono.just(1L));
        when(listOps.trim(redisKey, -10, -1)).thenReturn(Mono.just(true));
        when(redisTemplate.expire(redisKey, Duration.ofDays(7))).thenReturn(Mono.just(true));
    }

    @Nested
    @DisplayName("Semantic Cache Hit Path (Req 20)")
    class SemanticCacheHitTests {

        @Test
        @DisplayName("cache hit (>= 0.93) emits sources -> delta without consuming quota, saves Q&A pair, and trims Redis to 10 items")
        void cacheHit_returnsCachedAnswerWithoutConsumingQuota() {
            Document cachedDoc = new Document("What is RAG?", Map.of(
                    "userId", userId.toString(),
                    "type", "CACHE",
                    "answer", "Cached answer\nline2",
                    "sources", List.of("manual.pdf")
            ));
            UUID savedUserMsgId = UUID.randomUUID();

            java.util.concurrent.atomic.AtomicBoolean quotaSubscribed = new java.util.concurrent.atomic.AtomicBoolean(false);
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId))
                    .thenReturn(Mono.defer(() -> {
                        quotaSubscribed.set(true);
                        return Mono.just(false);
                    }));
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(cachedDoc));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                if (m.getId() == null) {
                    m.setId(m.getRole() == MessageRole.USER ? savedUserMsgId : UUID.randomUUID());
                }
                return m;
            });
            stubRedisHistoryWriteSuccess();

            StepVerifier.create(chatService.processIntialMessage(userId, "What is RAG?\r\n", conversationId))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("sources");
                        assertThat(sse.data()).isEqualTo(List.of("manual.pdf"));
                    })
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("delta");
                        assertThat(sse.data()).isEqualTo("Cached answer\nline2");
                    })
                    .verifyComplete();

            // Verify similarity search threshold 0.93 and topK=1
            ArgumentCaptor<SearchRequest> reqCaptor = ArgumentCaptor.forClass(SearchRequest.class);
            verify(vectorStore).similaritySearch(reqCaptor.capture());
            assertThat(reqCaptor.getValue().getSimilarityThreshold()).isEqualTo(0.93);
            assertThat(reqCaptor.getValue().getTopK()).isEqualTo(1);

            // Quota fallback Mono must NOT be subscribed and quota must NOT be consumed on cache hit
            assertThat(quotaSubscribed.get()).isFalse();
            verify(tokenUsageLimitQuota, times(0)).updateTokenUsageLimitQuota(any(), anyLong());

            // Verify Redis history sanitization, trimming to last 10 items, and 7-day TTL
            verify(listOps).rightPush(redisKey, "User: What is RAG?  ");
            verify(listOps).rightPush(redisKey, "Assistant: Cached answer line2");
            verify(listOps).trim(redisKey, -10, -1);
            verify(redisTemplate).expire(redisKey, Duration.ofDays(7));

            // Verify USER + paired ASSISTANT persisted
            ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
            verify(chatMessageRepository, times(2)).save(msgCaptor.capture());
            assertThat(msgCaptor.getAllValues().get(0).getRole()).isEqualTo(MessageRole.USER);
            assertThat(msgCaptor.getAllValues().get(1).getRole()).isEqualTo(MessageRole.ASSISTANT);
            assertThat(msgCaptor.getAllValues().get(1).getParentMessageId()).isEqualTo(savedUserMsgId);
        }

        @Test
        @DisplayName("cache hit for non-existent or foreign conversation throws 404")
        void cacheHit_foreignConversation_throws404() {
            Document cachedDoc = new Document("Q", Map.of("answer", "A", "sources", List.of()));
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(cachedDoc));
            when(conversationRepository.findByIdAndUserId(conversationId, userId)).thenReturn(Optional.empty());

            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    chatService.processIntialMessage(userId, "Q", conversationId))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("Redis error during cache hit emits graceful SSE error event")
        void cacheHit_redisError_emitsErrorEvent() {
            Document cachedDoc = new Document("Q", Map.of("answer", "A", "sources", List.of("a.pdf")));
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(cachedDoc));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                m.setId(UUID.randomUUID());
                return m;
            });
            when(listOps.rightPush(eq(redisKey), anyString())).thenReturn(Mono.error(new RuntimeException("Redis down")));
            when(listOps.trim(redisKey, -10, -1)).thenReturn(Mono.just(true));
            when(redisTemplate.expire(redisKey, Duration.ofDays(7))).thenReturn(Mono.just(true));

            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("error");
                        assertThat(sse.data()).isEqualTo("Stream interrupted due to an internal error.");
                    })
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("Cache Miss, Quota & Empty Context Guards (Req 21, 23)")
    class GuardPathTests {

        @Test
        @DisplayName("monthly token quota reached emits 400 ApiException without calling LLM or DB")
        void quotaSurpassed_emitsBadRequest() {
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(true));

            StepVerifier.create(chatService.processIntialMessage(userId, "Ask something", conversationId))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getMessage()).contains("token limit");
                    })
                    .verify();

            verifyNoInteractions(conversationRepository, chatMessageRepository, saveToCacheUtil);
        }

        @Test
        @DisplayName("cache miss with no uploaded document context throws 404 Not Found")
        void emptyDocumentContext_throws404() {
            when(vectorStore.similaritySearch(any(SearchRequest.class)))
                    .thenReturn(List.of()) // cache miss
                    .thenReturn(List.of()); // no NORMAL document chunks
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));

            StepVerifier.create(chatService.processIntialMessage(userId, "Ask without docs", conversationId))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(ex.getMessage()).contains("haven't uploaded any documents");
                    })
                    .verify();

            verifyNoInteractions(chatMessageRepository, saveToCacheUtil);
        }

        @Test
        @DisplayName("cache miss for missing or foreign conversation throws 404 Not Found")
        void cacheMiss_foreignConversation_throws404() {
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(conversationRepository.findByIdAndUserId(conversationId, userId)).thenReturn(Optional.empty());

            StepVerifier.create(chatService.processIntialMessage(userId, "Question", conversationId))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    })
                    .verify();
        }
    }

    @Nested
    @DisplayName("Cache Miss + Real HTTP SSE Streaming & Upstream Failure (Req 19, 21)")
    class SseStreamingTests {

        @Test
        @DisplayName("streams sources -> delta chunks -> completion, updates quota, trims Redis history, saves assistant & semantic cache")
        void cacheMiss_streamsSseAndFinalizesAllStores() {
            AtomicReference<String> capturedRequestBody = new AtomicReference<>();
            String sseResponse =
                    "data: {\"choices\":[{\"delta\":{\"content\":\"RAG \"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"grounded answer.\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{}}],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":50,\"total_tokens\":150}}\n\n" +
                    "data: [DONE]\n\n";

            mockLlmServer.createContext("/chat/completions", exchange -> {
                capturedRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = sseResponse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockLlmServer.start();

            Document chunk1 = new Document("Chunk 1 text", Map.of("fileName", "guide.pdf", "type", "NORMAL"));
            Document chunk2 = new Document("Chunk 2 text", Map.of("fileName", "guide.pdf", "type", "NORMAL"));
            Document chunk3 = new Document("Chunk 3 text", Map.of("fileName", "notes.txt", "type", "NORMAL"));

            when(vectorStore.similaritySearch(any(SearchRequest.class)))
                    .thenReturn(List.of()) // cache miss
                    .thenReturn(List.of(chunk1, chunk2, chunk3)); // top-4 NORMAL chunks
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(tokenUsageLimitQuota.updateTokenUsageLimitQuota(userId, 150L)).thenReturn(Mono.just(150L));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));

            UUID savedUserMsgId = UUID.randomUUID();
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                if (m.getId() == null) {
                    m.setId(m.getRole() == MessageRole.USER ? savedUserMsgId : UUID.randomUUID());
                }
                return m;
            });

            when(listOps.range(redisKey, 0, -1))
                    .thenReturn(Flux.just("User: Earlier Q", "Assistant: Earlier A"));
            stubRedisHistoryWriteSuccess();

            StepVerifier.create(chatService.processIntialMessage(userId, "Explain RAG", conversationId))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("sources");
                        // Distinct filenames only
                        assertThat(sse.data()).isEqualTo(List.of("guide.pdf", "notes.txt"));
                    })
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("delta");
                        assertThat(sse.data()).isEqualTo("RAG ");
                    })
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("delta");
                        assertThat(sse.data()).isEqualTo("grounded answer.");
                    })
                    .verifyComplete();

            // Verify history & context were injected into the prompt sent to LLM
            assertThat(capturedRequestBody.get())
                    .contains("Earlier Q")
                    .contains("Chunk 1 text")
                    .contains("Explain RAG");

            // Verify quota updated with parsed usage tokens
            verify(tokenUsageLimitQuota).updateTokenUsageLimitQuota(userId, 150L);

            // Verify Redis sliding window (max 10 items) + 7-day TTL
            verify(listOps).rightPush(redisKey, "User: Explain RAG");
            verify(listOps).rightPush(redisKey, "Assistant: RAG grounded answer.");
            verify(listOps).trim(redisKey, -10, -1);
            verify(redisTemplate).expire(redisKey, Duration.ofDays(7));

            // Verify semantic cache saved & ASSISTANT message linked via parentMessageId
            verify(saveToCacheUtil).saveToChach(
                    "Explain RAG",
                    userId,
                    "RAG grounded answer.",
                    List.of("guide.pdf", "notes.txt"),
                    savedUserMsgId.toString(),
                    conversationId.toString()
            );

            ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
            verify(chatMessageRepository, times(2)).save(msgCaptor.capture());
            ChatMessage assistantSaved = msgCaptor.getAllValues().get(1);
            assertThat(assistantSaved.getRole()).isEqualTo(MessageRole.ASSISTANT);
            assertThat(assistantSaved.getContent()).isEqualTo("RAG grounded answer.");
            assertThat(assistantSaved.getParentMessageId()).isEqualTo(savedUserMsgId);
        }

        @Test
        @DisplayName("upstream LLM error (5xx -> 502) emits sources followed by SSE error event")
        void upstreamLlmError_emitsErrorSseEvent() {
            mockLlmServer.createContext("/chat/completions", exchange -> {
                byte[] bytes = "{\"error\":\"upstream outage\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockLlmServer.start();

            Document chunk = new Document("Doc content", Map.of("fileName", "doc.pdf", "type", "NORMAL"));
            when(vectorStore.similaritySearch(any(SearchRequest.class)))
                    .thenReturn(List.of())
                    .thenReturn(List.of(chunk));
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                m.setId(UUID.randomUUID());
                return m;
            });
            when(listOps.range(redisKey, 0, -1)).thenReturn(Flux.empty());

            StepVerifier.create(chatService.processIntialMessage(userId, "Trigger 502", conversationId))
                    .assertNext(sse -> assertThat(sse.event()).isEqualTo("sources"))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("error");
                        assertThat(sse.data()).isEqualTo("Upstream AI service error");
                    })
                    .verifyComplete();

            verifyNoInteractions(saveToCacheUtil);
            verify(tokenUsageLimitQuota, times(0)).updateTokenUsageLimitQuota(any(), anyLong());
        }
    }

    @Nested
    @DisplayName("Stream Robustness: Malformed Chunks, Internal Errors & Client Cancel (Req 19, 21)")
    class StreamRobustnessTests {

        /** Serves the given raw SSE body from the stub LLM endpoint. */
        private void serveLlmStream(String sseBody) {
            mockLlmServer.createContext("/chat/completions", exchange -> {
                byte[] bytes = sseBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockLlmServer.start();
        }

        private void stubCacheMissWithOneChunk() {
            Document chunk = new Document("Doc content", Map.of("fileName", "doc.pdf", "type", "NORMAL"));
            when(vectorStore.similaritySearch(any(SearchRequest.class)))
                    .thenReturn(List.of())
                    .thenReturn(List.of(chunk));
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                if (m.getId() == null) {
                    m.setId(UUID.randomUUID());
                }
                return m;
            });
        }

        @Test
        @DisplayName("malformed JSON, empty-content, missing-content and usage:null chunks are skipped; valid deltas still stream")
        void malformedAndEmptyChunks_areSkipped() {
            serveLlmStream(
                    "data: this-is-not-json\n\n" +                                         // parse failure -> dropped
                    "data: {\"choices\":[{\"delta\":{\"content\":\"\"}}]}\n\n" +           // empty text -> dropped
                    "data: {\"choices\":[{\"delta\":{}}],\"usage\":null}\n\n" +           // no content, usage null -> dropped
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Only valid part\"}}]}\n\n" + // no usage node
                    "data: [DONE]\n\n");
            stubCacheMissWithOneChunk();
            when(listOps.range(redisKey, 0, -1)).thenReturn(Flux.empty());
            when(tokenUsageLimitQuota.updateTokenUsageLimitQuota(userId, 0L)).thenReturn(Mono.just(0L));
            stubRedisHistoryWriteSuccess();

            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId))
                    .assertNext(sse -> assertThat(sse.event()).isEqualTo("sources"))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("delta");
                        assertThat(sse.data()).isEqualTo("Only valid part");
                    })
                    .verifyComplete();

            // No usage block was ever received -> quota charged with 0 tokens, answer built from valid chunk only
            verify(tokenUsageLimitQuota).updateTokenUsageLimitQuota(userId, 0L);
            verify(listOps).rightPush(redisKey, "Assistant: Only valid part");
            verify(saveToCacheUtil).saveToChach(eq("Q"), eq(userId), eq("Only valid part"),
                    eq(List.of("doc.pdf")), anyString(), eq(conversationId.toString()));
        }

        @Test
        @DisplayName("non-ApiException failure (Redis history read down) -> generic 'Stream interrupted' SSE error, nothing persisted")
        void internalError_emitsGenericErrorEvent() {
            stubCacheMissWithOneChunk();
            when(listOps.range(redisKey, 0, -1)).thenReturn(Flux.error(new RuntimeException("Redis connection refused")));

            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("error");
                        // internal details must not leak to the client
                        assertThat(sse.data()).isEqualTo("Stream interrupted due to an internal error.");
                    })
                    .verifyComplete();

            verifyNoInteractions(saveToCacheUtil);
            verify(tokenUsageLimitQuota, times(0)).updateTokenUsageLimitQuota(any(), anyLong());
            verify(chatMessageRepository, times(1)).save(any(ChatMessage.class)); // only the USER message
        }

        @Test
        @DisplayName("client cancel on cache-miss stream after 'sources' -> no assistant reply, quota or cache write")
        void cacheMiss_clientCancel_stopsFinalization() {
            serveLlmStream(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n" +
                    "data: [DONE]\n\n");
            stubCacheMissWithOneChunk();
            when(listOps.range(redisKey, 0, -1)).thenReturn(Flux.empty());

            // request only 1 element so the cancel deterministically lands right after 'sources'
            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId), 1)
                    .assertNext(sse -> assertThat(sse.event()).isEqualTo("sources"))
                    .thenCancel()
                    .verify();

            verifyNoInteractions(saveToCacheUtil);
            verify(tokenUsageLimitQuota, times(0)).updateTokenUsageLimitQuota(any(), anyLong());
            verify(chatMessageRepository, times(1)).save(any(ChatMessage.class));
        }

        @Test
        @DisplayName("client cancel on cache-hit stream after 'sources' -> 'delta' is never delivered")
        void cacheHit_clientCancel() {
            Document cachedDoc = new Document("Q", Map.of("answer", "A", "sources", List.of("a.pdf")));
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(cachedDoc));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                m.setId(UUID.randomUUID());
                return m;
            });
            stubRedisHistoryWriteSuccess();

            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId), 1)
                    .assertNext(sse -> assertThat(sse.event()).isEqualTo("sources"))
                    .thenCancel()
                    .verify();

            verify(tokenUsageLimitQuota, times(0)).updateTokenUsageLimitQuota(any(), anyLong());
        }

        @Test
        @DisplayName("cache hit whose metadata lacks 'answer'/'sources' -> defaults to empty sources and empty delta")
        void cacheHit_missingMetadata_defaults() {
            Document cachedDoc = new Document("Q", Map.of("type", "CACHE"));
            when(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId)).thenReturn(Mono.just(false));
            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(cachedDoc));
            when(conversationRepository.findByIdAndUserId(conversationId, userId))
                    .thenReturn(Optional.of(conversation));
            when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> {
                ChatMessage m = inv.getArgument(0);
                m.setId(UUID.randomUUID());
                return m;
            });
            stubRedisHistoryWriteSuccess();

            StepVerifier.create(chatService.processIntialMessage(userId, "Q", conversationId))
                    .assertNext(sse -> assertThat(sse.data()).isEqualTo(List.of()))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("delta");
                        assertThat(sse.data()).isEqualTo("");
                    })
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("Manual Cache Clear & Rate-Limiter Fallback (Req 22, 24)")
    class CacheClearAndFallbackTests {

        @Test
        @DisplayName("deleteMycachedAnswers deletes only this user's CACHE vectors in PgVector")
        void deleteMyCachedAnswers_usesExactFilter() {
            chatService.deleteMycachedAnswers(userId);

            FilterExpressionBuilder b = new FilterExpressionBuilder();
            Filter.Expression expected = b.and(
                    b.eq("userId", userId.toString()),
                    b.eq("type", "CACHE")
            ).build();
            verify(vectorStore).delete(expected);
        }

        @Test
        @DisplayName("processMessageFallback emits 429 Too Many Requests ApiException")
        void fallback_emits429() {
            StepVerifier.create(chatService.processMessageFallback(
                            userId, "Prompt", conversationId, new RuntimeException("rate limited")))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    })
                    .verify();
        }
    }
}
