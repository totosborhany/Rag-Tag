package dev.totos.rag_hub.controllers;

import dev.totos.rag_hub.entity.Document;
import dev.totos.rag_hub.entity.DocumentStatus;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.records.DocumentResponse;
import dev.totos.rag_hub.service.ChatService;
import dev.totos.rag_hub.service.DocumentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 3 - Document Ingestion Pipeline.
 * Unit tests for {@link DocumentController} (Req 10, 12, 13, 14).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("DocumentController - upload limits, cache invalidation, listing & deletion")
class DocumentControllerTest {

    @Mock DocumentService documentService;
    @Mock ChatService chatService;

    DocumentController controller;
    UUID userId;
    Principal principal;
    User user;

    @BeforeEach
    void setUp() {
        controller = new DocumentController(documentService, chatService);
        userId = UUID.randomUUID();
        principal = () -> userId.toString();
        user = new User("mazen", "mazen@example.com", "hash");
        user.setId(userId);
    }

    static List<MultipartFile> txtFiles(int count) {
        return IntStream.rangeClosed(1, count)
                .<MultipartFile>mapToObj(i -> new MockMultipartFile("file", "f" + i + ".txt", "text/plain", ("text " + i).getBytes()))
                .toList();
    }

    List<Document> docsFor(List<MultipartFile> files) {
        return files.stream().map(f -> {
            Document d = new Document(user, f.getOriginalFilename(), f.getContentType(), 1, DocumentStatus.COMPLETED, f.getSize());
            d.setId(UUID.randomUUID());
            return d;
        }).toList();
    }

    @Nested
    @DisplayName("POST /documents - file-count boundaries (Req 10)")
    class UploadCount {

        @ParameterizedTest(name = "{0} file(s) -> {1}")
        @CsvSource({"1, 201", "2, 201", "4, 201", "5, 201"})
        @DisplayName("BVA - 1..5 files accepted")
        void validCounts(int count, int expectedStatus) throws Exception {
            List<MultipartFile> files = txtFiles(count);
            when(documentService.ingestFile(userId, files)).thenReturn(docsFor(files));

            ResponseEntity<Map<String, Object>> res = controller.UploadDocument(principal, files);

            assertThat(res.getStatusCode().value()).isEqualTo(expectedStatus);
            assertThat(res.getBody()).containsEntry("Message :", count + " documents have been successfully uploaded");
            @SuppressWarnings("unchecked")
            List<DocumentResponse> body = (List<DocumentResponse>) res.getBody().get("Documents : ");
            assertThat(body).hasSize(count).allSatisfy(d -> assertThat(d.status()).isEqualTo(DocumentStatus.COMPLETED));
        }

        @ParameterizedTest(name = "{0} files -> 400")
        @CsvSource({"6", "10"})
        @DisplayName("BVA - 6+ files rejected before any processing")
        void tooManyFiles(int count) {
            Throwable thrown = catchThrowable(() -> controller.UploadDocument(principal, txtFiles(count)));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class, ex -> {
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(ex.getMessage()).isEqualTo("Sorry you can only upload 5 files");
            });
            verifyNoInteractions(documentService, chatService);
        }

        @Test
        @DisplayName("BVA - 0 files (empty list) rejected")
        void zeroFiles() {
            Throwable thrown = catchThrowable(() -> controller.UploadDocument(principal, List.of()));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class, ex -> {
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(ex.getMessage()).isEqualTo("Please upload at least one file");
            });
            verifyNoInteractions(documentService, chatService);
        }

        @Test
        @DisplayName("null file list rejected")
        void nullFiles() {
            assertThat(catchThrowable(() -> controller.UploadDocument(principal, null))).isInstanceOf(ApiException.class);
            verifyNoInteractions(documentService, chatService);
        }
    }

    @Nested
    @DisplayName("Post-upload cache invalidation (Req 12)")
    class CacheInvalidation {

        @Test
        @DisplayName("successful upload -> user's cached RAG answers cleared AFTER ingestion")
        void cacheClearedAfterIngest() throws Exception {
            List<MultipartFile> files = txtFiles(1);
            when(documentService.ingestFile(userId, files)).thenReturn(docsFor(files));

            controller.UploadDocument(principal, files);

            InOrder order = inOrder(documentService, chatService);
            order.verify(documentService).ingestFile(userId, files);
            order.verify(chatService).deleteMycachedAnswers(userId);
        }

        @Test
        @DisplayName("failed ingestion -> cache NOT cleared")
        void cacheKeptOnFailure() throws Exception {
            List<MultipartFile> files = txtFiles(1);
            when(documentService.ingestFile(eq(userId), anyList()))
                    .thenThrow(new ApiException("File is not supported.", HttpStatus.BAD_REQUEST));

            assertThat(catchThrowable(() -> controller.UploadDocument(principal, files))).isInstanceOf(ApiException.class);
            verify(chatService, never()).deleteMycachedAnswers(any());
        }
    }

    @Nested
    @DisplayName("GET /documents and /documents/{id} (Req 13)")
    class Listing {

        @Test
        @DisplayName("paginated listing maps entities to DTOs and reports page metadata")
        void pagedListing() {
            Pageable pageable = PageRequest.of(1, 2);
            Document d1 = new Document(user, "a.pdf", "application/pdf", 3, DocumentStatus.COMPLETED, 100L);
            d1.setId(UUID.randomUUID());
            d1.setUploadedAt(LocalDateTime.of(2026, 12, 1, 9, 0));
            Document d2 = new Document(user, "b.txt", "text/plain", 1, DocumentStatus.COMPLETED, 10L);
            d2.setId(UUID.randomUUID());
            when(documentService.findMyDocuments(userId, pageable)).thenReturn(new PageImpl<>(List.of(d1, d2), pageable, 5));

            ResponseEntity<Map<String, Object>> res = controller.findMyDocuments(principal, pageable);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody())
                    .containsEntry("currentPage", 1)
                    .containsEntry("totalItems", 5L)
                    .containsEntry("totalPages", 3)
                    .containsEntry("pageSize", 2);
            assertThat(res.getBody().get("documents")).isEqualTo(List.of(
                    new DocumentResponse(d1.getId(), "a.pdf", d1.getUploadedAt(), "application/pdf", 100L, DocumentStatus.COMPLETED),
                    new DocumentResponse(d2.getId(), "b.txt", null, "text/plain", 10L, DocumentStatus.COMPLETED)));
        }

        @Test
        @DisplayName("empty page -> 200 with no documents")
        void emptyListing() {
            Pageable pageable = PageRequest.of(0, 10);
            when(documentService.findMyDocuments(userId, pageable)).thenReturn(new PageImpl<>(List.of(), pageable, 0));

            ResponseEntity<Map<String, Object>> res = controller.findMyDocuments(principal, pageable);

            assertThat(res.getBody()).containsEntry("totalItems", 0L).containsEntry("documents", List.of());
        }

        @Test
        @DisplayName("single owned document -> 200 with its DTO")
        void singleDocument() {
            UUID docId = UUID.randomUUID();
            Document d = new Document(user, "a.pdf", "application/pdf", 3, DocumentStatus.COMPLETED, 100L);
            d.setId(docId);
            when(documentService.findMyDocument(userId, docId)).thenReturn(d);

            ResponseEntity<Map<String, Object>> res = controller.findMyDocument(principal, docId);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(((DocumentResponse) res.getBody().get("Document : ")).id()).isEqualTo(docId);
        }

        @Test
        @DisplayName("someone else's document -> 404 propagated (user isolation)")
        void foreignDocument() {
            UUID docId = UUID.randomUUID();
            when(documentService.findMyDocument(userId, docId))
                    .thenThrow(new ApiException("Document not found or access denied", HttpStatus.NOT_FOUND));

            assertThat(catchThrowable(() -> controller.findMyDocument(principal, docId)))
                    .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Test
    @DisplayName("DELETE /documents/{id} -> 204 No Content, delegated with the caller's user id (Req 14)")
    void deleteDocument() {
        UUID docId = UUID.randomUUID();

        ResponseEntity<?> res = controller.deleteMyDocument(principal, docId);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(documentService).findMyDocumentAndDelete(userId, docId);
    }
}
