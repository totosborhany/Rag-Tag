package dev.totos.rag_hub.service;

import dev.totos.rag_hub.entity.ChatMessage;
import dev.totos.rag_hub.entity.Conversation;
import dev.totos.rag_hub.entity.MessageRole;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.ChatMessageRepository;
import dev.totos.rag_hub.repository.ConversationRepository;
import dev.totos.rag_hub.repository.DocumentRepository;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionAndRollbackIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private User newUser(String tag) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(new User(tag + "_" + id, tag + "_" + id + "@tx.local", "hash"));
    }

    private List<Document> findVectorsByConversation(UUID conversationId, String query) {
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        return vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query)
                        .topK(10)
                        .similarityThresholdAll()
                        .filterExpression(b.eq("conversationId", conversationId.toString()).build())
                        .build()
        );
    }

    @Test
    void deleteConversation_afterCommitFiresOnCommit_andDoesNotFireOnRollback() {
        User user = newUser("tx_conv");
        Conversation conv = conversationRepository.save(new Conversation(user, "Rollback Proof"));
        UUID convId = conv.getId();
        String redisKey = "chat:history:" + convId;

        redisTemplate.opsForList().rightPushAll(redisKey, "User: Hello", "Assistant: Hi");
        vectorStore.add(List.of(new Document(
                "transaction hook test content",
                Map.of("userId", user.getId().toString(), "conversationId", convId.toString(), "type", "CACHE")
        )));

        assertThat(redisTemplate.hasKey(redisKey)).isTrue();
        assertThat(findVectorsByConversation(convId, "transaction hook test content")).hasSize(1);

        // 1. Force rollback: DB delete must roll back AND afterCommit must NOT delete Redis/PgVector
        transactionTemplate.executeWithoutResult(status -> {
            conversationService.deleteConversation(user.getId(), convId);
            status.setRollbackOnly();
        });

        assertThat(conversationRepository.findById(convId)).isPresent();
        assertThat(redisTemplate.hasKey(redisKey)).isTrue();
        assertThat(findVectorsByConversation(convId, "transaction hook test content")).hasSize(1);

        // 2. Normal commit: DB row, Redis key, and PgVector entry must all be deleted
        conversationService.deleteConversation(user.getId(), convId);

        assertThat(conversationRepository.findById(convId)).isEmpty();
        assertThat(redisTemplate.hasKey(redisKey)).isFalse();
        assertThat(findVectorsByConversation(convId, "transaction hook test content")).isEmpty();
    }

    @Test
    void deleteMessage_afterCommitRemovesRedisAndVectorOnlyWhenCommitted() {
        User user = newUser("tx_msg");
        Conversation conv = conversationRepository.save(new Conversation(user, "Msg Hook"));
        UUID convId = conv.getId();

        ChatMessage userMsg = chatMessageRepository.save(new ChatMessage(MessageRole.USER, "Question A", null, conv));
        ChatMessage assistantMsg = new ChatMessage(MessageRole.ASSISTANT, "Answer A", null, conv);
        assistantMsg.setParentMessageId(userMsg.getId());
        chatMessageRepository.save(assistantMsg);

        String redisKey = "chat:history:" + convId;
        redisTemplate.opsForList().rightPushAll(redisKey, "User: Question A", "Assistant: Answer A", "User: Question B");

        vectorStore.add(List.of(new Document(
                "Question A",
                Map.of(
                        "userId", user.getId().toString(),
                        "id", userMsg.getId().toString(),
                        "conversationId", convId.toString(),
                        "type", "CACHE"
                )
        )));

        // 1. Rollback: message pair, Redis entries, and vector remain intact
        transactionTemplate.executeWithoutResult(status -> {
            conversationService.deleteMessage(user.getId(), convId, userMsg.getId());
            status.setRollbackOnly();
        });

        assertThat(chatMessageRepository.findById(userMsg.getId())).isPresent();
        assertThat(chatMessageRepository.findById(assistantMsg.getId())).isPresent();
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1))
                .containsExactly("User: Question A", "Assistant: Answer A", "User: Question B");
        assertThat(findVectorsByConversation(convId, "Question A")).hasSize(1);

        // 2. Commit: user+assistant rows removed, Redis entries removed (Question B kept), vector removed
        conversationService.deleteMessage(user.getId(), convId, userMsg.getId());

        assertThat(chatMessageRepository.findById(userMsg.getId())).isEmpty();
        assertThat(chatMessageRepository.findById(assistantMsg.getId())).isEmpty();
        assertThat(redisTemplate.opsForList().range(redisKey, 0, -1))
                .containsExactly("User: Question B");
        assertThat(findVectorsByConversation(convId, "Question A")).isEmpty();
    }

    @Test
    void documentIngest_rollsBackDatabaseWhenBatchContainsUnsupportedFile() {
        User user = newUser("tx_doc");
        String longText = "Spring Boot transactional rollback integration verification. ".repeat(12);

        MockMultipartFile validFile = new MockMultipartFile(
                "file", "valid.txt", "text/plain", longText.getBytes(StandardCharsets.UTF_8)
        );
        MockMultipartFile invalidFile = new MockMultipartFile(
                "file", "bad.exe", "application/octet-stream", "MZ".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> documentService.ingestFile(user.getId(), List.of(validFile, invalidFile)))
                .isInstanceOf(ApiException.class);

        assertThat(documentRepository.findByUserId(user.getId(), PageRequest.of(0, 10)).getTotalElements())
                .isZero();
    }
}
