package dev.totos.rag_hub.controllers;

import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.records.ChatMessageDto;
import dev.totos.rag_hub.records.ChatRequest;
import dev.totos.rag_hub.records.ConversationDto;
import dev.totos.rag_hub.records.CreateConversationRequest;
import dev.totos.rag_hub.records.cursorPageResponse;
import dev.totos.rag_hub.service.ChatService;
import dev.totos.rag_hub.service.ConversationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import reactor.test.publisher.TestPublisher;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 4 - Conversation & Message Management, and Module 5 - RAG chat entry point.
 * Unit tests for {@link ConversationController} (Req 15-19, 22).
 * The controller is called directly with mocked services: no Spring context.
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("ConversationController - CRUD, cursor paging, message deletion, SSE chat & cache clear")
class ConversationControllerTest {

    @Mock ConversationService conversationService;
    @Mock ChatService chatService;

    ConversationController controller;
    UUID userId;
    UUID conversationId;
    Principal principal;

    @BeforeEach
    void setUp() {
        controller = new ConversationController(conversationService, chatService);
        userId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        principal = () -> userId.toString();
    }

    ConversationDto dto(String title) {
        return new ConversationDto(conversationId, title, Instant.parse("2026-12-01T10:00:00Z"));
    }

    @Nested
    @DisplayName("Conversation CRUD (Req 15, 16)")
    class Crud {

        @Test
        @DisplayName("POST -> 201 with the created DTO, title and principal's userId passed to the service")
        void create_returns201() {
            when(conversationService.createConversation(userId, "My thread")).thenReturn(dto("My thread"));

            ResponseEntity<ConversationDto> res =
                    controller.createConversation(principal, new CreateConversationRequest("My thread"));

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(res.getBody()).isEqualTo(dto("My thread"));
        }

        @Test
        @DisplayName("POST for a deleted user -> service 404 propagates")
        void create_unknownUser_propagates404() {
            when(conversationService.createConversation(userId, "T"))
                    .thenThrow(new ApiException("User not found", HttpStatus.NOT_FOUND));

            assertThatThrownBy(() -> controller.createConversation(principal, new CreateConversationRequest("T")))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("GET list -> 200 with conversations, currentPage, totalItems, totalPages, pageSize")
        void list_wrapsPageMetadata() {
            Pageable pageable = PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "createdAt"));
            List<ConversationDto> content = List.of(dto("A"), dto("B"));
            when(conversationService.getConversationsForUser(userId, pageable))
                    .thenReturn(new PageImpl<>(content, pageable, 5));

            ResponseEntity<Map<String, Object>> res = controller.getUserConversations(principal, pageable);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody())
                    .containsEntry("conversations", content)
                    .containsEntry("currentPage", 1)
                    .containsEntry("totalItems", 5L)
                    .containsEntry("totalPages", 3)
                    .containsEntry("pageSize", 2)
                    .hasSize(5);
        }

        @Test
        @DisplayName("GET list with no conversations -> 200 with an empty list and zero totals")
        void list_empty() {
            Pageable pageable = PageRequest.of(0, 10);
            when(conversationService.getConversationsForUser(userId, pageable))
                    .thenReturn(new PageImpl<>(List.of(), pageable, 0));

            Map<String, Object> body = controller.getUserConversations(principal, pageable).getBody();

            assertThat(body)
                    .containsEntry("conversations", List.of())
                    .containsEntry("totalItems", 0L)
                    .containsEntry("totalPages", 0);
        }

        @Test
        @DisplayName("GET by id (owned) -> 200 with the DTO")
        void getById_owned() {
            when(conversationService.getConversationForUser(conversationId, userId)).thenReturn(dto("Mine"));

            ResponseEntity<ConversationDto> res = controller.getConversationById(conversationId, principal);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody().title()).isEqualTo("Mine");
        }

        @Test
        @DisplayName("GET by id (another user's or missing) -> 404 propagates (ownership isolation)")
        void getById_foreign_propagates404() {
            when(conversationService.getConversationForUser(conversationId, userId))
                    .thenThrow(new ApiException("Conversation not found", HttpStatus.NOT_FOUND));

            assertThatThrownBy(() -> controller.getConversationById(conversationId, principal))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("DELETE (owned) -> 204 with no body, service called with (userId, conversationId)")
        void delete_owned_returns204() {
            ResponseEntity<Void> res = controller.deleteConversation(principal, conversationId);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(res.getBody()).isNull();
            verify(conversationService).deleteConversation(userId, conversationId);
        }

        @Test
        @DisplayName("DELETE (another user's) -> 404 propagates")
        void delete_foreign_propagates404() {
            doThrow(new ApiException("Conversation not found", HttpStatus.NOT_FOUND))
                    .when(conversationService).deleteConversation(userId, conversationId);

            assertThatThrownBy(() -> controller.deleteConversation(principal, conversationId))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("principal that is not a UUID -> IllegalArgumentException, service never called")
        void malformedPrincipal_rejected() {
            Principal bad = () -> "not-a-uuid";

            assertThatThrownBy(() -> controller.getConversationById(conversationId, bad))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(conversationService);
        }
    }

    @Nested
    @DisplayName("GET /{id}/messages - cursor pagination (Req 17)")
    class Messages {

        @ParameterizedTest(name = "limit = {0}")
        @ValueSource(ints = {1, 5, 100})
        @DisplayName("BVA - valid limits and a null cursor are passed through unchanged")
        void nullCursor_limitPassedThrough(int limit) {
            cursorPageResponse page = new cursorPageResponse(List.of(), null, false);
            when(conversationService.getMessagesForConversation(userId, conversationId, null, limit)).thenReturn(page);

            ResponseEntity<cursorPageResponse> res =
                    controller.getConversationMessages(principal, conversationId, null, limit);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody()).isSameAs(page);
        }

        @Test
        @DisplayName("populated cursor is forwarded, and nextCursor / hasNext come back unchanged")
        void populatedCursor_forwarded() {
            Instant cursor = Instant.parse("2026-12-10T12:00:00Z");
            Instant next = Instant.parse("2026-12-10T11:00:00Z");
            ChatMessageDto msg = new ChatMessageDto(UUID.randomUUID(), MessageRole.USER, "hi", next);
            cursorPageResponse page = new cursorPageResponse(List.of(msg), next, true);
            when(conversationService.getMessagesForConversation(userId, conversationId, cursor, 1)).thenReturn(page);

            cursorPageResponse body = controller.getConversationMessages(principal, conversationId, cursor, 1).getBody();

            assertThat(body.messages()).containsExactly(msg);
            assertThat(body.nextCursor()).isEqualTo(next);
            assertThat(body.hasNext()).isTrue();
        }

        @ParameterizedTest(name = "limit = {0}")
        @ValueSource(ints = {0, 101})
        @DisplayName("BVA - out-of-range limit -> service 400 propagates")
        void invalidLimit_propagates400(int limit) {
            when(conversationService.getMessagesForConversation(userId, conversationId, null, limit))
                    .thenThrow(new ApiException("limit must be between 1 and 100", HttpStatus.BAD_REQUEST));

            assertThatThrownBy(() -> controller.getConversationMessages(principal, conversationId, null, limit))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Nested
    @DisplayName("DELETE /{cid}/messages/{mid} (Req 18)")
    class DeleteMessage {

        @Test
        @DisplayName("USER message -> 204, service called with (userId, conversationId, messageId)")
        void userMessage_returns204() {
            UUID messageId = UUID.randomUUID();

            ResponseEntity<Void> res = controller.deleteMessage(principal, conversationId, messageId);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            verify(conversationService).deleteMessage(userId, conversationId, messageId);
        }

        @Test
        @DisplayName("ASSISTANT message -> service 403 propagates")
        void assistantMessage_propagates403() {
            UUID messageId = UUID.randomUUID();
            doThrow(new ApiException("Cannot delete assistant messages", HttpStatus.FORBIDDEN))
                    .when(conversationService).deleteMessage(userId, conversationId, messageId);

            assertThatThrownBy(() -> controller.deleteMessage(principal, conversationId, messageId))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
    }

    @Nested
    @DisplayName("POST /{id}/messages - SSE chat stream (Req 19)")
    class SseChat {

        ServerSentEvent<Object> event(String name, Object data) {
            return ServerSentEvent.builder().event(name).data(data).build();
        }

        @Test
        @DisplayName("relays sources -> delta -> delta in order and completes; prompt + ids passed to ChatService")
        void streamsEventsInOrder() {
            when(chatService.processIntialMessage(userId, "Explain RAG", conversationId))
                    .thenReturn(Flux.just(
                            event("sources", List.of("guide.pdf")),
                            event("delta", "RAG "),
                            event("delta", "answer.")));

            StepVerifier.create(controller.sendChatMessage(principal, conversationId, new ChatRequest("Explain RAG")))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("sources");
                        assertThat(sse.data()).isEqualTo(List.of("guide.pdf"));
                    })
                    .assertNext(sse -> assertThat(sse.data()).isEqualTo("RAG "))
                    .assertNext(sse -> assertThat(sse.data()).isEqualTo("answer."))
                    .verifyComplete();
        }

        @Test
        @DisplayName("an in-stream SSE error event (e.g. upstream 502) is relayed as-is")
        void relaysErrorEvent() {
            when(chatService.processIntialMessage(userId, "Q", conversationId))
                    .thenReturn(Flux.just(
                            event("sources", List.of()),
                            event("error", "Upstream AI service error")));

            StepVerifier.create(controller.sendChatMessage(principal, conversationId, new ChatRequest("Q")))
                    .expectNextMatches(sse -> "sources".equals(sse.event()))
                    .assertNext(sse -> {
                        assertThat(sse.event()).isEqualTo("error");
                        assertThat(sse.data()).isEqualTo("Upstream AI service error");
                    })
                    .verifyComplete();
        }

        @Test
        @DisplayName("an error signal (quota reached -> 400, rate limited -> 429) propagates unchanged")
        void errorSignalPropagates() {
            when(chatService.processIntialMessage(userId, "Q", conversationId))
                    .thenReturn(Flux.error(new ApiException("You are sending queries too fast.", HttpStatus.TOO_MANY_REQUESTS)));

            StepVerifier.create(controller.sendChatMessage(principal, conversationId, new ChatRequest("Q")))
                    .expectErrorSatisfies(ex -> {
                        assertThat(ex).isInstanceOf(ApiException.class);
                        assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    })
                    .verify();
        }

        @Test
        @DisplayName("client disconnect cancels the upstream ChatService stream")
        void clientCancel_cancelsUpstream() {
            TestPublisher<ServerSentEvent<Object>> upstream = TestPublisher.create();
            when(chatService.processIntialMessage(userId, "Q", conversationId)).thenReturn(upstream.flux());

            StepVerifier.create(controller.sendChatMessage(principal, conversationId, new ChatRequest("Q")))
                    .then(() -> upstream.next(event("sources", List.of())))
                    .expectNextCount(1)
                    .thenCancel()
                    .verify();

            upstream.assertWasCancelled();
        }

        @Test
        @DisplayName("ChatService is not called for a non-UUID principal")
        void malformedPrincipal_noChatCall() {
            Principal bad = () -> "garbage";

            assertThatThrownBy(() -> controller.sendChatMessage(bad, conversationId, new ChatRequest("Q")))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(chatService);
        }
    }

    @Nested
    @DisplayName("DELETE /cache - manual cache clear (Req 22)")
    class CacheClear {

        @Test
        @DisplayName("-> 204 and clears only the caller's cached answers")
        void clearsCallersCache() {
            ResponseEntity<Void> res = controller.deleteConversationCache(principal);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            verify(chatService).deleteMycachedAnswers(userId);
            verifyNoInteractions(conversationService);
        }

        @Test
        @DisplayName("PgVector failure during clear propagates (no silent 204)")
        void vectorStoreFailurePropagates() {
            doThrow(new RuntimeException("PgVector offline")).when(chatService).deleteMycachedAnswers(any());

            assertThatThrownBy(() -> controller.deleteConversationCache(principal))
                    .hasMessage("PgVector offline");
        }
    }
}
