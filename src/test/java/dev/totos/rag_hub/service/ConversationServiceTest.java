package dev.totos.rag_hub.service;

import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.records.ChatMessageDto;
import dev.totos.rag_hub.records.ConversationDto;
import dev.totos.rag_hub.records.cursorPageResponse;
import dev.totos.rag_hub.repository.ChatMessageRepository;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("ConversationService Unit Tests")
class ConversationServiceTest {

    @Mock
    private VectorStore vectorStore;
    @Mock
    private RedisTemplate<String, String> redisTemplate;
    @Mock
    private ListOperations<String, String> listOperations;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ChatMessageRepository chatMessageRepository;

    private ConversationService conversationService;

    private UUID userAId;
    private UUID userBId;
    private User userA;

    @BeforeEach
    void setUp() {
        conversationService = new ConversationService(
                vectorStore,
                redisTemplate,
                conversationRepository,
                userRepository,
                chatMessageRepository
        );

        userAId = UUID.randomUUID();
        userBId = UUID.randomUUID();
        userA = new User("alice", "alice@example.com", "hashed-password");
        userA.setId(userAId);

        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private Conversation buildConversation(UUID id, User owner, String title, Instant createdAt) {
        Conversation conversation = new Conversation(owner, title);
        ReflectionTestUtils.setField(conversation, "id", id);
        ReflectionTestUtils.setField(conversation, "createdAt", createdAt);
        ReflectionTestUtils.setField(conversation, "updatedAt", createdAt);
        return conversation;
    }

    private ChatMessage buildMessage(UUID id, Conversation conversation, MessageRole role, String content,
                                     UUID parentMessageId, Instant createdAt) {
        ChatMessage message = new ChatMessage(role, content, null, conversation);
        message.setId(id);
        message.setParentMessageId(parentMessageId);
        ReflectionTestUtils.setField(message, "createdAt", createdAt);
        return message;
    }

    private void triggerAfterCommit() {
        List<TransactionSynchronization> synchronizations =
                new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
        for (TransactionSynchronization sync : synchronizations) {
            sync.afterCommit();
        }
    }

    @Nested
    @DisplayName("Conversation CRUD & Ownership Isolation")
    class ConversationCrudTests {

        @Test
        @DisplayName("createConversation persists conversation for existing user and returns DTO")
        void createConversation_validUser_returnsCreatedDto() {
            UUID convId = UUID.randomUUID();
            Instant createdAt = Instant.parse("2026-06-01T10:00:00Z");
            Conversation saved = buildConversation(convId, userA, "RAG Architecture Notes", createdAt);

            when(userRepository.findById(userAId)).thenReturn(Optional.of(userA));
            when(conversationRepository.save(any(Conversation.class))).thenReturn(saved);

            ConversationDto result = conversationService.createConversation(userAId, "RAG Architecture Notes");

            assertThat(result.id()).isEqualTo(convId);
            assertThat(result.title()).isEqualTo("RAG Architecture Notes");
            assertThat(result.createdAt()).isEqualTo(createdAt);

            ArgumentCaptor<Conversation> captor = ArgumentCaptor.forClass(Conversation.class);
            verify(conversationRepository).save(captor.capture());
            assertThat(captor.getValue().getTitle()).isEqualTo("RAG Architecture Notes");
            verifyNoInteractions(redisTemplate, vectorStore);
        }

        @Test
        @DisplayName("createConversation throws 404 when user does not exist")
        void createConversation_missingUser_throwsNotFound() {
            when(userRepository.findById(userAId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> conversationService.createConversation(userAId, "Test"))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("User not found")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            verify(conversationRepository, never()).save(any());
        }

        @Test
        @DisplayName("getConversationsForUser returns paginated DTOs for authenticated user")
        void getConversationsForUser_returnsMappedPage() {
            Pageable pageable = PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "createdAt"));
            Instant t1 = Instant.parse("2026-06-01T12:00:00Z");
            Instant t2 = Instant.parse("2026-06-01T11:00:00Z");
            Conversation c1 = buildConversation(UUID.randomUUID(), userA, "First", t1);
            Conversation c2 = buildConversation(UUID.randomUUID(), userA, "Second", t2);

            when(conversationRepository.findByUserId(userAId, pageable))
                    .thenReturn(new PageImpl<>(List.of(c1, c2), pageable, 2));

            Page<ConversationDto> page = conversationService.getConversationsForUser(userAId, pageable);

            assertThat(page.getTotalElements()).isEqualTo(2);
            assertThat(page.getTotalPages()).isEqualTo(1);
            assertThat(page.getContent()).containsExactly(
                    new ConversationDto(c1.getId(), "First", t1),
                    new ConversationDto(c2.getId(), "Second", t2)
            );
        }

        @Test
        @DisplayName("getConversationsForUser returns empty page when user has no conversations")
        void getConversationsForUser_noConversations_returnsEmptyPage() {
            Pageable pageable = PageRequest.of(0, 10);
            when(conversationRepository.findByUserId(userAId, pageable))
                    .thenReturn(Page.empty(pageable));

            Page<ConversationDto> page = conversationService.getConversationsForUser(userAId, pageable);

            assertThat(page.getContent()).isEmpty();
            assertThat(page.getTotalElements()).isZero();
        }

        @Test
        @DisplayName("getConversationForUser returns DTO for owner and throws 404 for another user or missing ID")
        void getConversationForUser_enforcesOwnershipIsolation() {
            UUID convId = UUID.randomUUID();
            Instant createdAt = Instant.parse("2026-06-01T10:00:00Z");
            Conversation conv = buildConversation(convId, userA, "Private Thread", createdAt);

            when(conversationRepository.findByIdAndUserId(convId, userAId)).thenReturn(Optional.of(conv));
            when(conversationRepository.findByIdAndUserId(convId, userBId)).thenReturn(Optional.empty());

            ConversationDto owned = conversationService.getConversationForUser(convId, userAId);
            assertThat(owned).isEqualTo(new ConversationDto(convId, "Private Thread", createdAt));

            assertThatThrownBy(() -> conversationService.getConversationForUser(convId, userBId))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("Conversation not found")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.NOT_FOUND);
        }

        @Test
        @DisplayName("deleteConversation deletes entity and cleans up Redis & PgVector only after commit")
        void deleteConversation_owned_deletesAndCleansUpAfterCommit() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "To Delete", Instant.now());

            when(conversationRepository.findByIdAndUserId(convId, userAId)).thenReturn(Optional.of(conv));

            conversationService.deleteConversation(userAId, convId);

            verify(conversationRepository).delete(conv);
            // Before commit, external stores must NOT be touched
            verifyNoInteractions(redisTemplate, vectorStore);
            assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);

            // Simulate transaction commit
            triggerAfterCommit();

            verify(redisTemplate).delete("chat:history:" + convId);

            FilterExpressionBuilder b = new FilterExpressionBuilder();
            Filter.Expression expectedFilter = b.and(
                    b.eq("userId", userAId.toString()),
                    b.eq("conversationId", convId.toString())
            ).build();
            verify(vectorStore).delete(expectedFilter);
        }

        @Test
        @DisplayName("deleteConversation does not run Redis or PgVector cleanup when transaction rolls back")
        void deleteConversation_rollback_doesNotTriggerExternalCleanup() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Rollback Thread", Instant.now());
            when(conversationRepository.findByIdAndUserId(convId, userAId)).thenReturn(Optional.of(conv));

            conversationService.deleteConversation(userAId, convId);

            verify(conversationRepository).delete(conv);
            // Do not trigger afterCommit (simulating rollback)
            verifyNoInteractions(redisTemplate, vectorStore);
        }

        @Test
        @DisplayName("deleteConversation throws 404 for nonexistent or other user's conversation with no side effects")
        void deleteConversation_notOwnedOrMissing_throwsNotFound() {
            UUID convId = UUID.randomUUID();
            when(conversationRepository.findByIdAndUserId(convId, userBId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> conversationService.deleteConversation(userBId, convId))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("Conversation not found or does not belong to user")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            verify(conversationRepository, never()).delete(any());
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
            verifyNoInteractions(redisTemplate, vectorStore);
        }
    }

    @Nested
    @DisplayName("Cursor-Based Message Pagination")
    class CursorPaginationTests {

        @ParameterizedTest
        @ValueSource(ints = {-10, -1, 0, 101, 500})
        @DisplayName("getMessagesForConversation rejects out-of-range limits with 400 Bad Request")
        void getMessages_invalidLimit_throwsBadRequest(int invalidLimit) {
            UUID convId = UUID.randomUUID();

            assertThatThrownBy(() ->
                    conversationService.getMessagesForConversation(userAId, convId, null, invalidLimit))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("Limit must be between 1 and 100")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.BAD_REQUEST);

            verifyNoInteractions(chatMessageRepository);
        }

        @Test
        @DisplayName("limit = 1 with more messages returns 1 message, hasNext = true, and nextCursor set")
        void getMessages_limitOne_moreMessagesExist_hasNextTrue() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Chat", Instant.parse("2026-06-01T10:00:00Z"));
            Instant t2 = Instant.parse("2026-06-01T10:02:00Z");
            Instant t1 = Instant.parse("2026-06-01T10:01:00Z");
            ChatMessage m2 = buildMessage(UUID.randomUUID(), conv, MessageRole.ASSISTANT, "A1", null, t2);
            ChatMessage m1 = buildMessage(UUID.randomUUID(), conv, MessageRole.USER, "Q1", null, t1);

            when(chatMessageRepository.findByConversationIdAndUserId(convId, userAId, PageRequest.of(0, 2)))
                    .thenReturn(List.of(m2, m1));

            cursorPageResponse response = conversationService.getMessagesForConversation(userAId, convId, null, 1);

            assertThat(response.messages()).containsExactly(
                    new ChatMessageDto(m2.getId(), MessageRole.ASSISTANT, "A1", t2)
            );
            assertThat(response.hasNext()).isTrue();
            assertThat(response.nextCursor()).isEqualTo(t2);
            verify(chatMessageRepository, never())
                    .findByConversationIdAndUserIdAndCreatedAtBefore(any(), any(), any(), any());
        }

        @Test
        @DisplayName("limit = 5 with exact 5 messages returns all 5 with hasNext = false and nextCursor = null")
        void getMessages_exactPageSize_hasNextFalse() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Chat", Instant.parse("2026-06-01T10:00:00Z"));
            List<ChatMessage> fiveMessages = new ArrayList<>();
            for (int i = 5; i >= 1; i--) {
                fiveMessages.add(buildMessage(
                        UUID.randomUUID(),
                        conv,
                        i % 2 == 0 ? MessageRole.ASSISTANT : MessageRole.USER,
                        "Msg " + i,
                        null,
                        Instant.parse("2026-06-01T10:0" + i + ":00Z")
                ));
            }

            when(chatMessageRepository.findByConversationIdAndUserId(convId, userAId, PageRequest.of(0, 6)))
                    .thenReturn(fiveMessages);

            cursorPageResponse response = conversationService.getMessagesForConversation(userAId, convId, null, 5);

            assertThat(response.messages()).hasSize(5);
            assertThat(response.hasNext()).isFalse();
            assertThat(response.nextCursor()).isNull();
        }

        @Test
        @DisplayName("limit = 100 (maximum valid limit) requests 101 rows and slices to 100 when more exist")
        void getMessages_limitHundred_acceptedAndSlicesCorrectly() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Bulk", Instant.parse("2026-06-01T00:00:00Z"));
            Instant base = Instant.parse("2026-06-01T12:00:00Z");
            List<ChatMessage> fetched = new ArrayList<>();
            for (int i = 0; i < 101; i++) {
                fetched.add(buildMessage(
                        UUID.randomUUID(),
                        conv,
                        MessageRole.USER,
                        "Msg " + i,
                        null,
                        base.minusSeconds(i)
                ));
            }

            when(chatMessageRepository.findByConversationIdAndUserId(convId, userAId, PageRequest.of(0, 101)))
                    .thenReturn(fetched);

            cursorPageResponse response = conversationService.getMessagesForConversation(userAId, convId, null, 100);

            assertThat(response.messages()).hasSize(100);
            assertThat(response.hasNext()).isTrue();
            assertThat(response.nextCursor()).isEqualTo(base.minusSeconds(99));
        }

        @Test
        @DisplayName("populated cursor delegates to createdAtBefore query and handles final partial page")
        void getMessages_populatedCursor_queriesBeforeTimestamp() {
            UUID convId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Chat", Instant.parse("2026-06-01T10:00:00Z"));
            Instant cursor = Instant.parse("2026-06-01T10:05:00Z");
            Instant t4 = Instant.parse("2026-06-01T10:04:00Z");
            Instant t3 = Instant.parse("2026-06-01T10:03:00Z");
            ChatMessage m4 = buildMessage(UUID.randomUUID(), conv, MessageRole.ASSISTANT, "A2", null, t4);
            ChatMessage m3 = buildMessage(UUID.randomUUID(), conv, MessageRole.USER, "Q2", null, t3);

            when(chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    convId, userAId, cursor, PageRequest.of(0, 6)))
                    .thenReturn(List.of(m4, m3));

            cursorPageResponse response = conversationService.getMessagesForConversation(userAId, convId, cursor, 5);

            assertThat(response.messages()).hasSize(2);
            assertThat(response.messages().get(0).content()).isEqualTo("A2");
            assertThat(response.messages().get(1).content()).isEqualTo("Q2");
            assertThat(response.hasNext()).isFalse();
            assertThat(response.nextCursor()).isNull();
            verify(chatMessageRepository, never()).findByConversationIdAndUserId(any(), any(), any());
        }

        @Test
        @DisplayName("empty conversation returns empty list with hasNext = false and nextCursor = null")
        void getMessages_emptyConversation_returnsEmptyCursorPage() {
            UUID convId = UUID.randomUUID();
            when(chatMessageRepository.findByConversationIdAndUserId(convId, userAId, PageRequest.of(0, 6)))
                    .thenReturn(List.of());

            cursorPageResponse response = conversationService.getMessagesForConversation(userAId, convId, null, 5);

            assertThat(response.messages()).isEmpty();
            assertThat(response.hasNext()).isFalse();
            assertThat(response.nextCursor()).isNull();
        }
    }

    @Nested
    @DisplayName("Message Deletion: USER Cascade vs ASSISTANT Forbidden")
    class MessageDeletionTests {

        @Test
        @DisplayName("deleteMessage for USER message deletes paired ASSISTANT reply and cleans Redis & PgVector after commit")
        void deleteMessage_userWithPairedAssistant_deletesBothAndCleansUpAfterCommit() {
            UUID convId = UUID.randomUUID();
            UUID userMsgId = UUID.randomUUID();
            UUID assistantMsgId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Q&A", Instant.now());

            ChatMessage userMsg = buildMessage(
                    userMsgId, conv, MessageRole.USER, "Line1\r\nLine2", null, Instant.now());
            ChatMessage assistantMsg = buildMessage(
                    assistantMsgId, conv, MessageRole.ASSISTANT, "Ans1\nAns2", userMsgId, Instant.now());

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(userMsgId, convId, userAId))
                    .thenReturn(userMsg);
            when(chatMessageRepository.findByParentMessageId(userMsgId))
                    .thenReturn(assistantMsg);
            when(redisTemplate.opsForList()).thenReturn(listOperations);

            conversationService.deleteMessage(userAId, convId, userMsgId);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<ChatMessage>> deletedCaptor = ArgumentCaptor.forClass(List.class);
            verify(chatMessageRepository).deleteAll(deletedCaptor.capture());
            assertThat(deletedCaptor.getValue()).containsExactly(userMsg, assistantMsg);

            // External stores untouched prior to commit
            verifyNoInteractions(listOperations, vectorStore);

            triggerAfterCommit();

            String expectedRedisKey = "chat:history:" + convId;
            verify(listOperations).remove(expectedRedisKey, 1, "User: Line1  Line2");
            verify(listOperations).remove(expectedRedisKey, 1, "Assistant: Ans1 Ans2");

            FilterExpressionBuilder b = new FilterExpressionBuilder();
            Filter.Expression expectedFilter = b.and(
                    b.eq("userId", userAId.toString()),
                    b.in("id", userMsgId.toString())
            ).build();
            verify(vectorStore).delete(expectedFilter);
        }

        @Test
        @DisplayName("deleteMessage for USER message without paired ASSISTANT deletes only USER message and cleans up")
        void deleteMessage_userWithoutPairedAssistant_deletesOnlyUserMessage() {
            UUID convId = UUID.randomUUID();
            UUID userMsgId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Orphan Q", Instant.now());

            ChatMessage userMsg = buildMessage(
                    userMsgId, conv, MessageRole.USER, "Unanswered question", null, Instant.now());

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(userMsgId, convId, userAId))
                    .thenReturn(userMsg);
            when(chatMessageRepository.findByParentMessageId(userMsgId))
                    .thenReturn(null);
            when(redisTemplate.opsForList()).thenReturn(listOperations);

            conversationService.deleteMessage(userAId, convId, userMsgId);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<ChatMessage>> deletedCaptor = ArgumentCaptor.forClass(List.class);
            verify(chatMessageRepository).deleteAll(deletedCaptor.capture());
            assertThat(deletedCaptor.getValue()).containsExactly(userMsg);

            triggerAfterCommit();

            verify(listOperations).remove("chat:history:" + convId, 1, "User: Unanswered question");
            verify(vectorStore).delete(any(Filter.Expression.class));
        }

        @Test
        @DisplayName("deleteMessage swallows vectorStore deletion exception inside afterCommit after Redis cleanup")
        void deleteMessage_vectorStoreFailureInAfterCommit_handledGracefully() {
            UUID convId = UUID.randomUUID();
            UUID userMsgId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Chat", Instant.now());
            ChatMessage userMsg = buildMessage(
                    userMsgId, conv, MessageRole.USER, "Hello", null, Instant.now());

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(userMsgId, convId, userAId))
                    .thenReturn(userMsg);
            when(chatMessageRepository.findByParentMessageId(userMsgId)).thenReturn(null);
            when(redisTemplate.opsForList()).thenReturn(listOperations);
            doThrow(new RuntimeException("PgVector unreachable"))
                    .when(vectorStore).delete(any(Filter.Expression.class));

            conversationService.deleteMessage(userAId, convId, userMsgId);

            assertThatCode(ConversationServiceTest.this::triggerAfterCommit).doesNotThrowAnyException();
            verify(listOperations).remove("chat:history:" + convId, 1, "User: Hello");
            verify(vectorStore).delete(any(Filter.Expression.class));
        }

        @Test
        @DisplayName("deleteMessage for ASSISTANT message throws 403 Forbidden with zero DB/Redis/PgVector side effects")
        void deleteMessage_assistantMessage_throwsForbiddenWithoutSideEffects() {
            UUID convId = UUID.randomUUID();
            UUID userMsgId = UUID.randomUUID();
            UUID assistantMsgId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Q&A", Instant.now());

            ChatMessage assistantMsg = buildMessage(
                    assistantMsgId, conv, MessageRole.ASSISTANT, "AI Answer", userMsgId, Instant.now());

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(assistantMsgId, convId, userAId))
                    .thenReturn(assistantMsg);

            assertThatThrownBy(() -> conversationService.deleteMessage(userAId, convId, assistantMsgId))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("Sorry you cant delete an answer")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.FORBIDDEN);

            verify(chatMessageRepository, never()).findByParentMessageId(any());
            verify(chatMessageRepository, never()).deleteAll(any());
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
            verifyNoInteractions(redisTemplate, vectorStore);
        }

        @Test
        @DisplayName("deleteMessage throws 404 when message does not exist, belongs to another user, or another conversation")
        void deleteMessage_notFoundOrWrongOwnerOrWrongConversation_throwsNotFound() {
            UUID convId = UUID.randomUUID();
            UUID msgId = UUID.randomUUID();

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(msgId, convId, userBId))
                    .thenReturn(null);

            assertThatThrownBy(() -> conversationService.deleteMessage(userBId, convId, msgId))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("Message not found or does not belong to user")
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            verify(chatMessageRepository, never()).findByParentMessageId(any());
            verify(chatMessageRepository, never()).deleteAll(any());
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
            verifyNoInteractions(redisTemplate, vectorStore);
        }

        @Test
        @DisplayName("deleteMessage does not touch Redis or PgVector if transaction rolls back")
        void deleteMessage_rollback_skipsExternalCleanup() {
            UUID convId = UUID.randomUUID();
            UUID userMsgId = UUID.randomUUID();
            Conversation conv = buildConversation(convId, userA, "Rollback", Instant.now());
            ChatMessage userMsg = buildMessage(
                    userMsgId, conv, MessageRole.USER, "Question", null, Instant.now());

            when(chatMessageRepository.findByIdAndConversationIdAndUserId(userMsgId, convId, userAId))
                    .thenReturn(userMsg);
            when(chatMessageRepository.findByParentMessageId(userMsgId)).thenReturn(null);

            conversationService.deleteMessage(userAId, convId, userMsgId);

            verify(chatMessageRepository).deleteAll(eq(List.of(userMsg)));
            // No afterCommit invoked
            verifyNoInteractions(redisTemplate, vectorStore);
        }
    }
}
