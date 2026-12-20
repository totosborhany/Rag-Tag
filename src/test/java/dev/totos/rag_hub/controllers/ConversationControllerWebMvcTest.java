package dev.totos.rag_hub.controllers;

import dev.totos.rag_hub.config.SecurityConfig;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.exception.GlobalExceptionHandler;
import dev.totos.rag_hub.records.ChatMessageDto;
import dev.totos.rag_hub.records.ConversationDto;
import dev.totos.rag_hub.records.cursorPageResponse;
import dev.totos.rag_hub.security.DelegatingAuthenticationEntryPoint;
import dev.totos.rag_hub.security.IpRateLimitingFilter;
import dev.totos.rag_hub.security.JwtAuthenticationFilter;
import dev.totos.rag_hub.security.RateLimitHandler;
import dev.totos.rag_hub.service.ChatService;
import dev.totos.rag_hub.service.ConversationService;
import dev.totos.rag_hub.service.JwtService;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.RemoteBucketBuilder;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("webmvc")
@WebMvcTest(ConversationController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        DelegatingAuthenticationEntryPoint.class,
        IpRateLimitingFilter.class,
        RateLimitHandler.class,
        GlobalExceptionHandler.class
})
@DisplayName("ConversationController WebMvc Slice Tests (@WebMvcTest + Spring Security)")
class ConversationControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ConversationService conversationService;

    @MockBean
    private ChatService chatService;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private ProxyManager<String> proxyManager;

    private UUID userAId;
    private UUID userBId;
    private Cookie userACookie;
    private Cookie userBCookie;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userAId = UUID.randomUUID();
        userBId = UUID.randomUUID();
        userACookie = new Cookie("accessToken", "token-user-a");
        userBCookie = new Cookie("accessToken", "token-user-b");

        // Allow IP rate limit filter through while exercising real filter chain
        RemoteBucketBuilder<String> bucketBuilder = mock(RemoteBucketBuilder.class);
        BucketProxy bucketProxy = mock(BucketProxy.class);
        when(proxyManager.builder()).thenReturn(bucketBuilder);
        when(bucketBuilder.build(anyString(), any(Supplier.class))).thenReturn(bucketProxy);
        when(bucketProxy.tryConsumeAndReturnRemaining(1)).thenReturn(ConsumptionProbe.consumed(9, 0));

        when(jwtService.validateAccessToken("token-user-a")).thenReturn(true);
        when(jwtService.extractUserIdFromAccess("token-user-a")).thenReturn(userAId);
        when(jwtService.validateAccessToken("token-user-b")).thenReturn(true);
        when(jwtService.extractUserIdFromAccess("token-user-b")).thenReturn(userBId);
    }

    @Nested
    @DisplayName("Authentication & Security Enforcement")
    class AuthenticationTests {

        @Test
        @DisplayName("unauthenticated requests to all conversation and message endpoints return 401 JSON")
        void unauthenticatedRequests_return401() throws Exception {
            UUID convId = UUID.randomUUID();
            UUID msgId = UUID.randomUUID();

            mockMvc.perform(post("/api/v1/conversations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"Unauth\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401))
                    .andExpect(jsonPath("$.path").value("/api/v1/conversations"));

            mockMvc.perform(get("/api/v1/conversations"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            mockMvc.perform(get("/api/v1/conversations/{id}", convId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            mockMvc.perform(delete("/api/v1/conversations/{id}", convId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, msgId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("expired JWT cookie returns 401 Unauthorized")
        void expiredJwtCookie_returns401() throws Exception {
            when(jwtService.validateAccessToken("expired-token"))
                    .thenThrow(new ExpiredJwtException(null, null, "expired"));

            mockMvc.perform(get("/api/v1/conversations")
                            .cookie(new Cookie("accessToken", "expired-token")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            verifyNoInteractions(conversationService);
        }
    }

    @Nested
    @DisplayName("Conversation CRUD Endpoints")
    class ConversationCrudEndpointTests {

        @Test
        @DisplayName("POST /api/v1/conversations creates conversation and returns 201 with DTO")
        void createConversation_validRequest_returns201() throws Exception {
            UUID convId = UUID.randomUUID();
            Instant createdAt = Instant.parse("2026-06-01T10:00:00Z");
            when(conversationService.createConversation(userAId, "Spring Boot Q&A"))
                    .thenReturn(new ConversationDto(convId, "Spring Boot Q&A", createdAt));

            mockMvc.perform(post("/api/v1/conversations")
                            .cookie(userACookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"Spring Boot Q&A\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("X-Rate-Limit-Remaining", "9"))
                    .andExpect(jsonPath("$.id").value(convId.toString()))
                    .andExpect(jsonPath("$.title").value("Spring Boot Q&A"))
                    .andExpect(jsonPath("$.createdAt").value(createdAt.toString()));

            verify(conversationService).createConversation(userAId, "Spring Boot Q&A");
        }

        @Test
        @DisplayName("POST /api/v1/conversations rejects blank title with 400 validation map")
        void createConversation_blankTitle_returns400() throws Exception {
            mockMvc.perform(post("/api/v1/conversations")
                            .cookie(userACookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"   \"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.errors.title").value("title is required"));

            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("POST /api/v1/conversations rejects missing title and malformed JSON with 400")
        void createConversation_missingTitleOrMalformedJson_returns400() throws Exception {
            mockMvc.perform(post("/api/v1/conversations")
                            .cookie(userACookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.title").value("title is required"));

            mockMvc.perform(post("/api/v1/conversations")
                            .cookie(userACookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{bad-json"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Required request body is missing or malformed JSON"));

            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("GET /api/v1/conversations uses default pagination and returns expected wrapper structure")
        void getUserConversations_defaultPagination_returns200() throws Exception {
            UUID convId = UUID.randomUUID();
            Instant createdAt = Instant.parse("2026-06-01T10:00:00Z");
            Page<ConversationDto> page = new PageImpl<>(
                    List.of(new ConversationDto(convId, "Thread 1", createdAt)),
                    PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt")),
                    1
            );
            when(conversationService.getConversationsForUser(eq(userAId), any(Pageable.class)))
                    .thenReturn(page);

            mockMvc.perform(get("/api/v1/conversations").cookie(userACookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.conversations[0].id").value(convId.toString()))
                    .andExpect(jsonPath("$.conversations[0].title").value("Thread 1"))
                    .andExpect(jsonPath("$.currentPage").value(0))
                    .andExpect(jsonPath("$.totalItems").value(1))
                    .andExpect(jsonPath("$.totalPages").value(1))
                    .andExpect(jsonPath("$.pageSize").value(10));

            ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
            verify(conversationService).getConversationsForUser(eq(userAId), pageableCaptor.capture());
            assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(0);
            assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(10);
            assertThat(pageableCaptor.getValue().getSort().getOrderFor("createdAt").getDirection())
                    .isEqualTo(Sort.Direction.DESC);
        }

        @Test
        @DisplayName("GET /api/v1/conversations/{id} returns 200 for owner and 404 for another user or missing ID")
        void getConversationById_ownedVsUnauthorized() throws Exception {
            UUID convId = UUID.randomUUID();
            Instant createdAt = Instant.parse("2026-06-01T10:00:00Z");
            when(conversationService.getConversationForUser(convId, userAId))
                    .thenReturn(new ConversationDto(convId, "Alice Chat", createdAt));
            when(conversationService.getConversationForUser(convId, userBId))
                    .thenThrow(new ApiException("Conversation not found", HttpStatus.NOT_FOUND));

            mockMvc.perform(get("/api/v1/conversations/{id}", convId).cookie(userACookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(convId.toString()))
                    .andExpect(jsonPath("$.title").value("Alice Chat"));

            mockMvc.perform(get("/api/v1/conversations/{id}", convId).cookie(userBCookie))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.error").value("Conversation not found"));
        }

        @Test
        @DisplayName("GET /api/v1/conversations/{id} with invalid UUID returns 404 per GlobalExceptionHandler")
        void getConversationById_invalidUuid_returns404() throws Exception {
            mockMvc.perform(get("/api/v1/conversations/not-a-valid-uuid").cookie(userACookie))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));

            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("DELETE /api/v1/conversations/{id} returns 204 for owner and 404 for another user")
        void deleteConversation_ownedVsOtherUser() throws Exception {
            UUID convId = UUID.randomUUID();
            doNothing().when(conversationService).deleteConversation(userAId, convId);
            doThrow(new ApiException("Conversation not found or does not belong to user", HttpStatus.NOT_FOUND))
                    .when(conversationService).deleteConversation(userBId, convId);

            mockMvc.perform(delete("/api/v1/conversations/{id}", convId).cookie(userACookie))
                    .andExpect(status().isNoContent())
                    .andExpect(content().string(""));

            mockMvc.perform(delete("/api/v1/conversations/{id}", convId).cookie(userBCookie))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.error").value("Conversation not found or does not belong to user"));
        }
    }

    @Nested
    @DisplayName("Cursor Pagination & Message Deletion Endpoints")
    class MessageEndpointsTests {

        @Test
        @DisplayName("GET /api/v1/conversations/{id}/messages uses default limit=5 and null cursor")
        void getMessages_defaults() throws Exception {
            UUID convId = UUID.randomUUID();
            UUID msgId = UUID.randomUUID();
            Instant ts = Instant.parse("2026-06-01T10:05:00Z");
            cursorPageResponse pageResponse = new cursorPageResponse(
                    List.of(new ChatMessageDto(msgId, MessageRole.USER, "Hi", ts)),
                    ts,
                    true
            );
            when(conversationService.getMessagesForConversation(userAId, convId, null, 5))
                    .thenReturn(pageResponse);

            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId).cookie(userACookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.messages[0].id").value(msgId.toString()))
                    .andExpect(jsonPath("$.messages[0].role").value("USER"))
                    .andExpect(jsonPath("$.messages[0].content").value("Hi"))
                    .andExpect(jsonPath("$.nextCursor").value(ts.toString()))
                    .andExpect(jsonPath("$.hasNext").value(true));
        }

        @ParameterizedTest
        @ValueSource(ints = {1, 5, 100})
        @DisplayName("GET /api/v1/conversations/{id}/messages accepts valid boundary limits (1, 5, 100)")
        void getMessages_validBoundaryLimits_return200(int limit) throws Exception {
            UUID convId = UUID.randomUUID();
            when(conversationService.getMessagesForConversation(userAId, convId, null, limit))
                    .thenReturn(new cursorPageResponse(List.of(), null, false));

            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId)
                            .param("limit", String.valueOf(limit))
                            .cookie(userACookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.hasNext").value(false));

            verify(conversationService).getMessagesForConversation(userAId, convId, null, limit);
        }

        @ParameterizedTest
        @ValueSource(ints = {0, 101})
        @DisplayName("GET /api/v1/conversations/{id}/messages returns 400 for out-of-range limits (0, 101)")
        void getMessages_invalidBoundaryLimits_return400(int invalidLimit) throws Exception {
            UUID convId = UUID.randomUUID();
            when(conversationService.getMessagesForConversation(userAId, convId, null, invalidLimit))
                    .thenThrow(new ApiException("Limit must be between 1 and 100", HttpStatus.BAD_REQUEST));

            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId)
                            .param("limit", String.valueOf(invalidLimit))
                            .cookie(userACookie))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("Limit must be between 1 and 100"));
        }

        @Test
        @DisplayName("GET /api/v1/conversations/{id}/messages binds ISO-8601 cursor and rejects malformed cursor")
        void getMessages_cursorBindingAndMalformedCursor() throws Exception {
            UUID convId = UUID.randomUUID();
            Instant cursor = Instant.parse("2026-06-01T10:05:00Z");
            when(conversationService.getMessagesForConversation(userAId, convId, cursor, 10))
                    .thenReturn(new cursorPageResponse(List.of(), null, false));

            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId)
                            .param("cursor", cursor.toString())
                            .param("limit", "10")
                            .cookie(userACookie))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.messages").isEmpty())
                    .andExpect(jsonPath("$.hasNext").value(false));

            verify(conversationService).getMessagesForConversation(userAId, convId, cursor, 10);

            // Malformed Instant cursor triggers MethodArgumentTypeMismatchException -> 404
            mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId)
                            .param("cursor", "not-an-instant")
                            .cookie(userACookie))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        @Test
        @DisplayName("DELETE /api/v1/conversations/{cid}/messages/{mid} returns 204 for USER message")
        void deleteMessage_userMessage_returns204() throws Exception {
            UUID convId = UUID.randomUUID();
            UUID msgId = UUID.randomUUID();
            doNothing().when(conversationService).deleteMessage(userAId, convId, msgId);

            mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, msgId)
                            .cookie(userACookie))
                    .andExpect(status().isNoContent())
                    .andExpect(content().string(""));

            verify(conversationService).deleteMessage(userAId, convId, msgId);
        }

        @Test
        @DisplayName("DELETE /api/v1/conversations/{cid}/messages/{mid} returns 403 for ASSISTANT message")
        void deleteMessage_assistantMessage_returns403() throws Exception {
            UUID convId = UUID.randomUUID();
            UUID assistantMsgId = UUID.randomUUID();
            doThrow(new ApiException("Sorry you cant delete an answer", HttpStatus.FORBIDDEN))
                    .when(conversationService).deleteMessage(userAId, convId, assistantMsgId);

            mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, assistantMsgId)
                            .cookie(userACookie))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.error").value("Sorry you cant delete an answer"))
                    .andExpect(jsonPath("$.path")
                            .value("/api/v1/conversations/" + convId + "/messages/" + assistantMsgId));
        }

        @Test
        @DisplayName("DELETE /api/v1/conversations/{cid}/messages/{mid} returns 404 for unowned or nonexistent message")
        void deleteMessage_notFoundOrOtherUser_returns404() throws Exception {
            UUID convId = UUID.randomUUID();
            UUID msgId = UUID.randomUUID();
            doThrow(new ApiException("Message not found or does not belong to user", HttpStatus.NOT_FOUND))
                    .when(conversationService).deleteMessage(userBId, convId, msgId);

            mockMvc.perform(delete("/api/v1/conversations/{cid}/messages/{mid}", convId, msgId)
                            .cookie(userBCookie))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.error").value("Message not found or does not belong to user"));
        }
    }

    @Nested
    @DisplayName("RAG Chat SSE & Semantic Cache Endpoints (Req 19, 22, 24, 25)")
    class ChatAndCacheEndpoints {

        @Test
        @DisplayName("POST /{id}/messages streams SSE 'sources' then 'delta' events from ChatService for the authenticated user")
        void sendChatMessage_streamsSseEvents() throws Exception {
            UUID convId = UUID.randomUUID();
            Flux<ServerSentEvent<Object>> stream = Flux.just(
                    ServerSentEvent.<Object>builder(List.of("guide.pdf")).event("sources").build(),
                    ServerSentEvent.<Object>builder("Hello").event("delta").build(),
                    ServerSentEvent.<Object>builder(" world").event("delta").build());
            when(chatService.processIntialMessage(userAId, "What is RAG?", convId)).thenReturn(stream);

            MvcResult async = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                            .cookie(userACookie)
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"What is RAG?\"}"))
                    .andExpect(request().asyncStarted())
                    .andReturn();

            // Events are flushed to the client while streaming (before the async completion dispatch, see D14)
            async.getAsyncResult(5_000);
            String body = async.getResponse().getContentAsString();

            assertThat(async.getResponse().getStatus()).isEqualTo(200);
            assertThat(async.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
            assertThat(body).contains("event:sources", "guide.pdf", "event:delta", "Hello", " world");
            assertThat(body.indexOf("event:sources")).isLessThan(body.indexOf("event:delta"));
            verify(chatService).processIntialMessage(userAId, "What is RAG?", convId);
        }

        @Test
        @Tag("known-defect")
        @DisplayName("D14: async completion dispatch of the SSE stream must stay authorized (SecurityConfig does not permit DispatcherType.ASYNC)")
        void sendChatMessage_asyncCompletionDispatch_mustBeAuthorized() throws Exception {
            UUID convId = UUID.randomUUID();
            when(chatService.processIntialMessage(userAId, "What is RAG?", convId)).thenReturn(
                    Flux.just(ServerSentEvent.<Object>builder("Hello").event("delta").build()));

            MvcResult async = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                            .cookie(userACookie)
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"What is RAG?\"}"))
                    .andExpect(request().asyncStarted())
                    .andReturn();

            // The container re-dispatches (DispatcherType.ASYNC) through the security chain when the Flux completes.
            // JwtAuthenticationFilter (OncePerRequestFilter) skips async dispatches and never saves the context,
            // so AuthorizationFilter sees an anonymous user -> 401 / "response is already committed".
            mockMvc.perform(asyncDispatch(async))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("POST /{id}/messages accepts the 1-char and 500-char prompt boundaries")
        void sendChatMessage_boundaryLengths_accepted() throws Exception {
            UUID convId = UUID.randomUUID();
            when(chatService.processIntialMessage(eq(userAId), anyString(), eq(convId)))
                    .thenReturn(Flux.just(ServerSentEvent.<Object>builder("ok").event("delta").build()));

            for (String prompt : List.of("a", "x".repeat(500))) {
                mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                                .cookie(userACookie)
                                .accept(MediaType.TEXT_EVENT_STREAM)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"message\":\"" + prompt + "\"}"))
                        .andExpect(request().asyncStarted());
            }
            verify(chatService).processIntialMessage(userAId, "a", convId);
            verify(chatService).processIntialMessage(userAId, "x".repeat(500), convId);
        }

        @ParameterizedTest(name = "invalid prompt payload: {0}")
        @ValueSource(strings = {"{\"message\":\"\"}", "{\"message\":\"   \"}", "{}", "{\"message\":\"__501__\"}"})
        @DisplayName("POST /{id}/messages rejects blank, missing and 501-char prompts with 400 before calling ChatService")
        void sendChatMessage_invalidPrompt_returns400(String payload) throws Exception {
            String json = payload.replace("__501__", "y".repeat(501));

            mockMvc.perform(post("/api/v1/conversations/{id}/messages", UUID.randomUUID())
                            .cookie(userACookie)
                            .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest());

            verifyNoInteractions(chatService);
        }

        @Test
        @DisplayName("POST /{id}/messages without a JWT cookie returns 401 and never reaches ChatService")
        void sendChatMessage_unauthenticated_returns401() throws Exception {
            mockMvc.perform(post("/api/v1/conversations/{id}/messages", UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"hi\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            verifyNoInteractions(chatService);
        }

        @Test
        @DisplayName("POST /{id}/messages forwards the 429 fallback event emitted by ChatService when the LLM limiter is exhausted")
        void sendChatMessage_rateLimitedFallback_isStreamed() throws Exception {
            UUID convId = UUID.randomUUID();
            when(chatService.processIntialMessage(userAId, "6th prompt", convId)).thenReturn(Flux.just(
                    ServerSentEvent.<Object>builder("Too many requests, please wait").event("error").build()));

            MvcResult async = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                            .cookie(userACookie)
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"6th prompt\"}"))
                    .andExpect(request().asyncStarted())
                    .andReturn();

            async.getAsyncResult(5_000);
            assertThat(async.getResponse().getContentAsString()).contains("event:error", "Too many requests");
        }

        @Test
        @DisplayName("POST /{id}/messages surfaces a stream error (doOnError path) without leaking a 2xx success body")
        void sendChatMessage_streamError_isPropagated() throws Exception {
            UUID convId = UUID.randomUUID();
            when(chatService.processIntialMessage(userAId, "boom", convId)).thenReturn(
                    Flux.concat(Flux.just(ServerSentEvent.<Object>builder("partial").event("delta").build()),
                            Flux.error(new IllegalStateException("LLM stream broke"))));

            MvcResult async = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                            .cookie(userACookie)
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"boom\"}"))
                    .andExpect(request().asyncStarted())
                    .andReturn();

            async.getAsyncResult(5_000);
            assertThat(async.getResponse().getContentAsString()).contains("partial").doesNotContain("LLM stream broke");
        }

        @Test
        @DisplayName("DELETE /cache returns 204 and clears only the authenticated user's cached answers")
        void deleteCache_returns204_forCaller() throws Exception {
            mockMvc.perform(delete("/api/v1/conversations/cache").cookie(userACookie))
                    .andExpect(status().isNoContent())
                    .andExpect(content().string(""));

            verify(chatService).deleteMycachedAnswers(userAId);
            verify(chatService, never()).deleteMycachedAnswers(userBId);
            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("DELETE /cache without authentication returns 401 and clears nothing")
        void deleteCache_unauthenticated_returns401() throws Exception {
            mockMvc.perform(delete("/api/v1/conversations/cache"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            verifyNoInteractions(chatService);
        }
    }
}
