package dev.totos.rag_hub.repository;

import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.Document;
import dev.totos.rag_hub.entity.DocumentStatus;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RepositoryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private User createSavedUser(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(new User(prefix + "_" + suffix, prefix + "_" + suffix + "@test.local", "hashed"));
    }

    @Test
    void userRepository_enforcesUniqueConstraintsAndLookupQueries() {
        User user = createSavedUser("uniq");

        assertThat(userRepository.existsByEmailOrUsername(user.getEmail(), "other_name")).isTrue();
        assertThat(userRepository.existsByEmailOrUsername("other@test.local", user.getUsername())).isTrue();
        assertThat(userRepository.existsByEmailOrUsername("missing@test.local", "missing_name")).isFalse();
        assertThat(userRepository.findByEmail(user.getEmail())).isPresent();
        assertThat(userRepository.findByEmail("unknown@test.local")).isEmpty();

        User duplicateEmail = new User("other_" + UUID.randomUUID().toString().substring(0, 8), user.getEmail(), "pw");
        assertThatThrownBy(() -> userRepository.saveAndFlush(duplicateEmail))
                .isInstanceOf(DataIntegrityViolationException.class);

        User duplicateUsername = new User(user.getUsername(), "other_" + UUID.randomUUID() + "@test.local", "pw");
        assertThatThrownBy(() -> userRepository.saveAndFlush(duplicateUsername))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void documentRepository_enforcesTenantScopingPaginationAndDelete() {
        User owner = createSavedUser("doc_owner");
        User other = createSavedUser("doc_other");

        Document d1 = documentRepository.save(new Document(owner, "alpha.txt", "text/plain", 2, DocumentStatus.COMPLETED, 100L));
        Document d2 = documentRepository.save(new Document(owner, "beta.pdf", "application/pdf", 3, DocumentStatus.COMPLETED, 200L));
        Document d3 = documentRepository.save(new Document(owner, "gamma.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 4, DocumentStatus.COMPLETED, 300L));
        documentRepository.save(new Document(other, "secret.txt", "text/plain", 1, DocumentStatus.COMPLETED, 50L));

        Page<Document> page0 = documentRepository.findByUserId(
                owner.getId(),
                PageRequest.of(0, 2, Sort.by(Sort.Direction.ASC, "fileName"))
        );
        assertThat(page0.getTotalElements()).isEqualTo(3);
        assertThat(page0.getTotalPages()).isEqualTo(2);
        assertThat(page0.getContent()).extracting(Document::getFileName).containsExactly("alpha.txt", "beta.pdf");

        // Owner vs cross-user lookup
        assertThat(documentRepository.findDocumentByIdAndUserId(owner.getId(), d1.getId())).isPresent();
        assertThat(documentRepository.findDocumentByIdAndUserId(other.getId(), d1.getId())).isEmpty();

        // Cross-user delete must affect 0 rows; owner delete affects 1 row
        assertThat(documentRepository.deleteByIdAndUserId(d2.getId(), other.getId())).isZero();
        assertThat(documentRepository.deleteByIdAndUserId(d2.getId(), owner.getId())).isEqualTo(1);
        assertThat(documentRepository.findById(d2.getId())).isEmpty();

        // Batch delete by userId
        long deletedRemaining = transactionTemplate.execute(status -> documentRepository.deleteByUserId(owner.getId()));
        assertThat(deletedRemaining).isEqualTo(2);
        assertThat(documentRepository.findById(d3.getId())).isEmpty();
        assertThat(documentRepository.findByUserId(other.getId(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @Test
    void chatMessageRepository_cursorPaginationAndParentLinkageWorkAgainstPostgres() throws InterruptedException {
        User owner = createSavedUser("msg_owner");
        User other = createSavedUser("msg_other");
        Conversation conv = conversationRepository.save(new Conversation(owner, "Cursor Test"));

        assertThat(conversationRepository.existsByIdAndUserId(conv.getId(), owner.getId())).isTrue();
        assertThat(conversationRepository.existsByIdAndUserId(conv.getId(), other.getId())).isFalse();
        assertThat(conversationRepository.findByIdAndUserId(conv.getId(), other.getId())).isEmpty();

        ChatMessage u1 = chatMessageRepository.save(new ChatMessage(MessageRole.USER, "Q1", null, conv));
        Thread.sleep(15);
        ChatMessage a1 = new ChatMessage(MessageRole.ASSISTANT, "A1", null, conv);
        a1.setParentMessageId(u1.getId());
        chatMessageRepository.save(a1);
        Thread.sleep(15);
        ChatMessage u2 = chatMessageRepository.save(new ChatMessage(MessageRole.USER, "Q2", null, conv));
        Thread.sleep(15);
        ChatMessage a2 = new ChatMessage(MessageRole.ASSISTANT, "A2", null, conv);
        a2.setParentMessageId(u2.getId());
        chatMessageRepository.save(a2);

        List<ChatMessage> firstPage = chatMessageRepository.findByConversationIdAndUserId(
                conv.getId(), owner.getId(), PageRequest.of(0, 2)
        );
        assertThat(firstPage).extracting(ChatMessage::getContent).containsExactly("A2", "Q2");

        Instant cursor = firstPage.get(firstPage.size() - 1).getCreatedAt();
        List<ChatMessage> secondPage = chatMessageRepository.findByConversationIdAndUserIdAndCreatedAtBefore(
                conv.getId(), owner.getId(), cursor, PageRequest.of(0, 2)
        );
        assertThat(secondPage).extracting(ChatMessage::getContent).containsExactly("A1", "Q1");

        // Cross-user isolation on message query
        assertThat(chatMessageRepository.findByIdAndConversationIdAndUserId(u1.getId(), conv.getId(), other.getId())).isNull();
        assertThat(chatMessageRepository.findByParentMessageId(u1.getId()).getId()).isEqualTo(a1.getId());

        // Deleting user cascades to conversations and messages
        userRepository.deleteById(owner.getId());
        assertThat(conversationRepository.findById(conv.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(u1.getId())).isEmpty();
    }
}
