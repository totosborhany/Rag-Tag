package dev.totos.rag_hub.utils;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("SaveToCacheUtil - Semantic Cache Persistence & Metadata (Req 20, 21)")
class SaveToCacheUtilTest {

    @Mock
    private VectorStore vectorStore;

    private SaveToCacheUtil saveToCacheUtil;

    @BeforeEach
    void setUp() {
        saveToCacheUtil = new SaveToCacheUtil(vectorStore);
    }

    @Test
    @DisplayName("saves semantic cache Document with exact metadata keys (userId, type=CACHE, answer, sources, id, conversationId)")
    @SuppressWarnings("unchecked")
    void saveToCache_populatesAllMetadataAndCallsVectorStore() {
        UUID userId = UUID.randomUUID();
        String msgId = UUID.randomUUID().toString();
        String convId = UUID.randomUUID().toString();

        saveToCacheUtil.saveToChach(
                "What is RAG?",
                userId,
                "Retrieval-Augmented Generation",
                List.of("guide.pdf", "notes.txt"),
                msgId,
                convId
        );

        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());

        assertThat(captor.getValue()).hasSize(1);
        Document saved = captor.getValue().get(0);
        assertThat(saved.getText()).isEqualTo("What is RAG?");
        assertThat(saved.getMetadata())
                .containsEntry("userId", userId.toString())
                .containsEntry("type", "CACHE")
                .containsEntry("answer", "Retrieval-Augmented Generation")
                .containsEntry("sources", List.of("guide.pdf", "notes.txt"))
                .containsEntry("id", msgId)
                .containsEntry("conversationId", convId);
    }

    @Test
    @DisplayName("safely defaults null optional fields (answer, sources, conversationId) without throwing")
    @SuppressWarnings("unchecked")
    void saveToCache_handlesNullFieldsGracefully() {
        UUID userId = UUID.randomUUID();
        saveToCacheUtil.saveToChach("Question", userId, null, null, "msg-1", null);

        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());

        Document saved = captor.getValue().get(0);
        assertThat(saved.getMetadata())
                .containsEntry("userId", userId.toString())
                .containsEntry("id", "msg-1")
                .containsEntry("type", "CACHE")
                .containsEntry("answer", "")
                .containsEntry("sources", List.of())
                .containsEntry("conversationId", "");
    }

    @Test
    @DisplayName("null userId / message id -> Document rejects null metadata values; error is swallowed and nothing is cached")
    void saveToCache_nullUserIdAndId_isSwallowed() {
        assertThatCode(() -> saveToCacheUtil.saveToChach("Q", null, "A", List.of("doc.pdf"), null, "cid-1"))
                .doesNotThrowAnyException();

        verifyNoInteractions(vectorStore);
    }

    @Test
    @DisplayName("catches and logs VectorStore exceptions without propagating out of async cache save")
    void saveToCache_vectorStoreError_doesNotThrow() {
        doThrow(new RuntimeException("PgVector offline")).when(vectorStore).add(anyList());

        assertThatCode(() -> saveToCacheUtil.saveToChach(
                "Q", UUID.randomUUID(), "A", List.of("doc.pdf"), "id-1", "cid-1"))
                .doesNotThrowAnyException();

        verify(vectorStore).add(anyList());
    }
}
