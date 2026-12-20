package dev.totos.rag_hub.repository;

import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.support.SharedTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("repository")
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DisplayName("Conversation & ChatMessage Repository Tests (@DataJpaTest + PostgreSQL)")
class ConversationAndChatMessageRepositoryTest {

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        SharedTestContainers.registerPostgresProperties(registry);
    }

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private TestEntityManager entityManager;

    private User userA;
    private User userB;

    @BeforeEach
    void setUp() {
        userA = userRepository.saveAndFlush(new User("alice_repo", "alice_repo@example.com", "hashA"));
        userB = userRepository.saveAndFlush(new User("bob_repo", "bob_repo@example.com", "hashB"));
    }

    private Conversation persistConversation(User owner, String title, Instant createdAt) {
        Conversation conv = conversationRepository.saveAndFlush(new Conversation(owner, title));
        entityManager.getEntityManager()
                .createNativeQuery("UPDATE conversations SET created_at = :ts, updated_at = :ts WHERE id = :id")
                .setParameter("ts", Timestamp.from(createdAt))
                .setParameter("id", conv.getId())
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
        return conversationRepository.findById(conv.getId()).orElseThrow();
    }

    private ChatMessage persistMessage(Conversation conv, MessageRole role, String content,
                                       UUID parentMessageId, Instant createdAt) {
        Conversation managedConv = conversationRepository.getReferenceById(conv.getId());
        ChatMessage msg = new ChatMessage(role, content, null, managedConv);
        msg.setParentMessageId(parentMessageId);
        ChatMessage saved = chatMessageRepository.saveAndFlush(msg);
        entityManager.getEntityManager()
                .createNativeQuery("UPDATE chat_messages SET created_at = :ts WHERE id = :id")
                .setParameter("ts", Timestamp.from(createdAt))
                .setParameter("id", saved.getId())
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
        return chatMessageRepository.findById(saved.getId()).orElseThrow();
    }

    @Nested
    @DisplayName("Conversation CRUD & Ownership Queries")
    class ConversationRepositoryTests {

        @Test
        @DisplayName("saves, retrieves, updates, and deletes conversation")
        void conversationCrudLifecycle() {
            Conversation created = conversationRepository.saveAndFlush(new Conversation(userA, "Initial Title"));

            assertThat(created.getId()).isNotNull();
            assertThat(created.getTitle()).isEqualTo("Initial Title");
            assertThat(created.getCreatedAt()).isNotNull();
            assertThat(created.getUpdatedAt()).isNotNull();

            created.setTitle("Updated Title");
            conversationRepository.saveAndFlush(created);
            entityManager.clear();

            Conversation reloaded = conversationRepository.findById(created.getId()).orElseThrow();
            assertThat(reloaded.getTitle()).isEqualTo("Updated Title");

            conversationRepository.delete(reloaded);
            conversationRepository.flush();

            assertThat(conversationRepository.findById(created.getId())).isEmpty();
        }

        @Test
        @DisplayName("findByUserId isolates conversations per user and honors DESC pagination")
        void findByUserId_isolatesAndPaginates() {
            Instant base = Instant.parse("2026-06-01T10:00:00Z");
            Conversation a1 = persistConversation(userA, "A1", base.plusSeconds(10));
            Conversation a2 = persistConversation(userA, "A2", base.plusSeconds(20));
            Conversation a3 = persistConversation(userA, "A3", base.plusSeconds(30));
            persistConversation(userB, "B1", base.plusSeconds(40));

            Page<Conversation> page0 = conversationRepository.findByUserId(
                    userA.getId(), PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "createdAt")));
            Page<Conversation> page1 = conversationRepository.findByUserId(
                    userA.getId(), PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "createdAt")));

            assertThat(page0.getTotalElements()).isEqualTo(3);
            assertThat(page0.getTotalPages()).isEqualTo(2);
            assertThat(page0.getContent()).extracting(Conversation::getId)
                    .containsExactly(a3.getId(), a2.getId());
            assertThat(page1.getContent()).extracting(Conversation::getId)
                    .containsExactly(a1.getId());
        }

        @Test
        @DisplayName("findByIdAndUserId and existsByIdAndUserId enforce strict user ownership")
        void ownershipQueries_blockOtherUser() {
            Conversation convA = conversationRepository.saveAndFlush(new Conversation(userA, "Alice Secret"));

            Optional<Conversation> ownerLookup = conversationRepository.findByIdAndUserId(convA.getId(), userA.getId());
            Optional<Conversation> intruderLookup = conversationRepository.findByIdAndUserId(convA.getId(), userB.getId());

            assertThat(ownerLookup).isPresent();
            assertThat(intruderLookup).isEmpty();
            assertThat(conversationRepository.existsByIdAndUserId(convA.getId(), userA.getId())).isTrue();
            assertThat(conversationRepository.existsByIdAndUserId(convA.getId(), userB.getId())).isFalse();
            assertThat(conversationRepository.existsByIdAndUserId(UUID.randomUUID(), userA.getId())).isFalse();
        }
    }

    @Nested
    @DisplayName("Message Pairing, Ownership, Cascade & Referential Integrity")
    class RelationshipAndCascadeTests {

        @Test
        @DisplayName("USER and paired ASSISTANT messages link via parentMessageId")
        void findByParentMessageId_returnsPairedAssistantOrNull() {
            Conversation conv = conversationRepository.saveAndFlush(new Conversation(userA, "Pairing"));
            Instant t1 = Instant.parse("2026-06-01T10:00:00Z");
            ChatMessage userMsg = persistMessage(conv, MessageRole.USER, "What is RAG?", null, t1);
            ChatMessage assistantMsg = persistMessage(
                    conv, MessageRole.ASSISTANT, "Retrieval-Augmented Generation", userMsg.getId(), t1.plusSeconds(1));
            ChatMessage orphanUserMsg = persistMessage(conv, MessageRole.USER, "Orphan?", null, t1.plusSeconds(2));

            ChatMessage found = chatMessageRepository.findByParentMessageId(userMsg.getId());
            assertThat(found).isNotNull();
            assertThat(found.getId()).isEqualTo(assistantMsg.getId());
            assertThat(found.getRole()).isEqualTo(MessageRole.ASSISTANT);
            assertThat(found.getParentMessageId()).isEqualTo(userMsg.getId());

            assertThat(chatMessageRepository.findByParentMessageId(orphanUserMsg.getId())).isNull();
        }

        @Test
        @DisplayName("findByIdAndConversationIdAndUserId enforces message, conversation, and user match")
        void findByIdAndConversationIdAndUserId_enforcesTripleIsolation() {
            Conversation convA1 = conversationRepository.saveAndFlush(new Conversation(userA, "A1"));
            Conversation convA2 = conversationRepository.saveAndFlush(new Conversation(userA, "A2"));
            ChatMessage msg = persistMessage(convA1, MessageRole.USER, "Owned message", null,
                    Instant.parse("2026-06-01T10:00:00Z"));

            assertThat(chatMessageRepository.findByIdAndConversationIdAndUserId(
                    msg.getId(), convA1.getId(), userA.getId())).isNotNull();
            // Wrong user
            assertThat(chatMessageRepository.findByIdAndConversationIdAndUserId(
                    msg.getId(), convA1.getId(), userB.getId())).isNull();
            // Wrong conversation of same user
            assertThat(chatMessageRepository.findByIdAndConversationIdAndUserId(
                    msg.getId(), convA2.getId(), userA.getId())).isNull();
            // Nonexistent message
            assertThat(chatMessageRepository.findByIdAndConversationIdAndUserId(
                    UUID.randomUUID(), convA1.getId(), userA.getId())).isNull();
        }

        @Test
        @DisplayName("deleting a Conversation cascades deletion to its ChatMessages while preserving others")
        void deleteConversation_cascadesToMessages() {
            Conversation convToDelete = conversationRepository.saveAndFlush(new Conversation(userA, "Delete Me"));
            Conversation convToKeep = conversationRepository.saveAndFlush(new Conversation(userA, "Keep Me"));
            Instant t = Instant.parse("2026-06-01T10:00:00Z");

            ChatMessage m1 = persistMessage(convToDelete, MessageRole.USER, "Q1", null, t);
            ChatMessage m2 = persistMessage(convToDelete, MessageRole.ASSISTANT, "A1", m1.getId(), t.plusSeconds(1));
            ChatMessage kept = persistMessage(convToKeep, MessageRole.USER, "Safe Q", null, t.plusSeconds(2));

            Conversation managed = conversationRepository.findById(convToDelete.getId()).orElseThrow();
            conversationRepository.delete(managed);
            conversationRepository.flush();
            entityManager.clear();

            assertThat(conversationRepository.findById(convToDelete.getId())).isEmpty();
            assertThat(chatMessageRepository.findById(m1.getId())).isEmpty();
            assertThat(chatMessageRepository.findById(m2.getId())).isEmpty();
            assertThat(chatMessageRepository.findById(kept.getId())).isPresent();
        }

        @Test
        @DisplayName("deleting a User cascades deletion to their Conversations and ChatMessages")
        void deleteUser_cascadesToConversationsAndMessages() {
            Conversation convA = conversationRepository.saveAndFlush(new Conversation(userA, "Alice Conv"));
            Conversation convB = conversationRepository.saveAndFlush(new Conversation(userB, "Bob Conv"));
            Instant t = Instant.parse("2026-06-01T10:00:00Z");
            ChatMessage msgA = persistMessage(convA, MessageRole.USER, "Alice msg", null, t);
            ChatMessage msgB = persistMessage(convB, MessageRole.USER, "Bob msg", null, t);

            User managedA = userRepository.findById(userA.getId()).orElseThrow();
            userRepository.delete(managedA);
            userRepository.flush();
            entityManager.clear();

            assertThat(conversationRepository.findById(convA.getId())).isEmpty();
            assertThat(chatMessageRepository.findById(msgA.getId())).isEmpty();
            assertThat(conversationRepository.findById(convB.getId())).isPresent();
            assertThat(chatMessageRepository.findById(msgB.getId())).isPresent();
        }

        @Test
        @DisplayName("persisting Conversation with null user violates NOT NULL constraint")
        void conversationWithNullUser_throwsDataIntegrityViolation() {
            assertThatThrownBy(() -> conversationRepository.saveAndFlush(new Conversation(null, "No Owner")))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("persisting Conversation with null title violates NOT NULL constraint")
        void conversationWithNullTitle_throwsDataIntegrityViolation() {
            assertThatThrownBy(() -> conversationRepository.saveAndFlush(new Conversation(userA, null)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("persisting ChatMessage with null conversation violates NOT NULL constraint")
        void messageWithNullConversation_throwsDataIntegrityViolation() {
            assertThatThrownBy(() -> chatMessageRepository.saveAndFlush(
                    new ChatMessage(MessageRole.USER, "No Conv", null, null)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("persisting ChatMessage with null role violates NOT NULL constraint")
        void messageWithNullRole_throwsDataIntegrityViolation() {
            Conversation conv = conversationRepository.saveAndFlush(new Conversation(userA, "Valid"));
            assertThatThrownBy(() -> chatMessageRepository.saveAndFlush(
                    new ChatMessage(null, "No Role", null, conv)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("persisting ChatMessage with null content violates NOT NULL constraint")
        void messageWithNullContent_throwsDataIntegrityViolation() {
            Conversation conv = conversationRepository.saveAndFlush(new Conversation(userA, "Valid"));
            assertThatThrownBy(() -> chatMessageRepository.saveAndFlush(
                    new ChatMessage(MessageRole.USER, null, null, conv)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Nested
    @DisplayName("Cursor Pagination Queries & Ordering")
    class CursorPaginationQueryTests {

        @Test
        @DisplayName("multi-page cursor traversal returns all messages in DESC order with no duplicates or gaps")
        void multiPageCursorTraversal_exactOrderNoDuplicatesOrGaps() {
            Conversation conv = conversationRepository.saveAndFlush(new Conversation(userA, "Paginated"));
            Instant base = Instant.parse("2026-06-01T10:00:00Z");

            List<UUID> chronologicalIds = new ArrayList<>();
            for (int i = 1; i <= 7; i++) {
                ChatMessage msg = persistMessage(
                        conv,
                        i % 2 == 1 ? MessageRole.USER : MessageRole.ASSISTANT,
                        "Message #" + i,
                        null,
                        base.plusSeconds(i * 10L)
                );
                chronologicalIds.add(msg.getId());
            }

            int limit = 3;
            List<UUID> collectedIds = new ArrayList<>();

            // Page 1 (cursor = null)
            List<ChatMessage> raw1 = chatMessageRepository.findByConversationIdAndUserId(
                    conv.getId(), userA.getId(), PageRequest.of(0, limit + 1));
            assertThat(raw1).hasSize(4); // hasNext = true
            List<ChatMessage> page1 = raw1.subList(0, limit);
            page1.forEach(m -> collectedIds.add(m.getId()));
            Instant cursor1 = page1.get(page1.size() - 1).getCreatedAt();

            // Page 2 (cursor = last item of page 1)
            List<ChatMessage> raw2 = chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    conv.getId(), userA.getId(), cursor1, PageRequest.of(0, limit + 1));
            assertThat(raw2).hasSize(4); // hasNext = true
            List<ChatMessage> page2 = raw2.subList(0, limit);
            page2.forEach(m -> collectedIds.add(m.getId()));
            Instant cursor2 = page2.get(page2.size() - 1).getCreatedAt();

            // Page 3 (final page with 1 remaining message)
            List<ChatMessage> raw3 = chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    conv.getId(), userA.getId(), cursor2, PageRequest.of(0, limit + 1));
            assertThat(raw3).hasSize(1); // hasNext = false
            raw3.forEach(m -> collectedIds.add(m.getId()));

            // Verify exact reverse chronological order with zero duplicates/gaps
            List<UUID> expectedDescending = chronologicalIds.reversed();
            assertThat(collectedIds).containsExactlyElementsOf(expectedDescending);
        }

        @Test
        @DisplayName("exact multiple page size returns exact limit on final page with no extra row")
        void exactMultiplePageSize_noOffByOne() {
            Conversation conv = conversationRepository.saveAndFlush(new Conversation(userA, "Exact 6"));
            Instant base = Instant.parse("2026-06-01T12:00:00Z");
            for (int i = 1; i <= 6; i++) {
                persistMessage(conv, MessageRole.USER, "M" + i, null, base.plusSeconds(i));
            }

            List<ChatMessage> raw1 = chatMessageRepository.findByConversationIdAndUserId(
                    conv.getId(), userA.getId(), PageRequest.of(0, 4));
            assertThat(raw1).hasSize(4); // 3 + 1 lookahead => hasNext = true
            Instant nextCursor = raw1.get(2).getCreatedAt();

            List<ChatMessage> raw2 = chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    conv.getId(), userA.getId(), nextCursor, PageRequest.of(0, 4));
            assertThat(raw2).hasSize(3); // exact limit, no extra row => hasNext = false
        }

        @Test
        @DisplayName("empty conversation, cursor before oldest message, and other user's access return empty")
        void edgeCases_emptyAndOwnershipIsolated() {
            Conversation emptyConv = conversationRepository.saveAndFlush(new Conversation(userA, "Empty"));
            Conversation convA = conversationRepository.saveAndFlush(new Conversation(userA, "Alice Messages"));
            Conversation otherConv = conversationRepository.saveAndFlush(new Conversation(userA, "Other Conv"));

            Instant t1 = Instant.parse("2026-06-01T10:00:00Z");
            Instant t2 = Instant.parse("2026-06-01T10:05:00Z");
            persistMessage(convA, MessageRole.USER, "Alice M1", null, t1);
            ChatMessage otherConvMsg = persistMessage(otherConv, MessageRole.USER, "Other M1", null, t2);

            // Empty conversation
            assertThat(chatMessageRepository.findByConversationIdAndUserId(
                    emptyConv.getId(), userA.getId(), PageRequest.of(0, 6))).isEmpty();

            // Cursor earlier than oldest message
            assertThat(chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    convA.getId(), userA.getId(), t1, PageRequest.of(0, 6))).isEmpty();

            // User B querying User A's conversation gets empty results on both queries
            assertThat(chatMessageRepository.findByConversationIdAndUserId(
                    convA.getId(), userB.getId(), PageRequest.of(0, 6))).isEmpty();
            assertThat(chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    convA.getId(), userB.getId(), t2, PageRequest.of(0, 6))).isEmpty();

            // Cursor timestamp from another conversation only filters within convA and never leaks otherConv messages
            List<ChatMessage> filtered = chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                    convA.getId(), userA.getId(), otherConvMsg.getCreatedAt(), PageRequest.of(0, 6));
            assertThat(filtered).hasSize(1);
            assertThat(filtered.get(0).getContent()).isEqualTo("Alice M1");
        }
    }
}
