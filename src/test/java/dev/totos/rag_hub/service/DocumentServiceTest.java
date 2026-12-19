package dev.totos.rag_hub.service;

import dev.totos.rag_hub.entity.Document;
import dev.totos.rag_hub.entity.DocumentStatus;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.exception.GlobalExceptionHandler;
import dev.totos.rag_hub.repository.DocumentRepository;
import dev.totos.rag_hub.utils.ProcessSingleFileUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 3 - Document Ingestion Pipeline.
 * Unit tests for {@link DocumentService} (Req 10, 11, 13, 14).
 * {@link ProcessSingleFileUtil} is mocked here; it is tested with the real Tika reader in its own class.
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("DocumentService - validation, ingestion, listing, isolation & deletion")
class DocumentServiceTest {

    static final String PDF = "application/pdf";
    static final String TXT = "text/plain";
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Mock DocumentRepository documentRepository;
    @Mock ProcessSingleFileUtil processSingleFileUtil;
    @Mock VectorStore vectorStore;

    @InjectMocks DocumentService documentService;

    UUID userId;
    User user;
    final List<File> tempFilesSeen = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        userId = UUID.randomUUID();
        user = new User("mazen", "mazen@example.com", "hash");
        user.setId(userId);
        // the util normally parses + embeds; here it just echoes a Document built from the upload
        lenient().when(processSingleFileUtil.processSingleFile(any(), eq(userId), any(), any()))
                .thenAnswer(inv -> {
                    MultipartFile f = inv.getArgument(0);
                    tempFilesSeen.add(inv.getArgument(3));
                    return CompletableFuture.completedFuture(
                            new Document(user, f.getOriginalFilename(), f.getContentType(), 1, DocumentStatus.COMPLETED, f.getSize()));
                });
    }

    @AfterEach
    void cleanTempFiles() {
        tempFilesSeen.forEach(File::delete);
    }

    static MockMultipartFile file(String name, String mime, String content) {
        return new MockMultipartFile("file", name, mime, content.getBytes(StandardCharsets.UTF_8));
    }

    @Nested
    @DisplayName("File type validation - extension AND MIME type (Req 10)")
    class Validation {

        @ParameterizedTest(name = "{0} ({1}) accepted")
        @CsvSource({
                "report.pdf,  application/pdf",
                "notes.txt,   text/plain",
                "thesis.docx, application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "REPORT.PDF,  application/pdf",
                "my.final.notes.TXT, text/plain"
        })
        @DisplayName("EP - valid classes (case-insensitive extension, multi-dot names)")
        void validTypes(String name, String mime) throws Exception {
            List<Document> docs = documentService.ingestFile(userId, List.of(file(name, mime, "hello world")));

            assertThat(docs).hasSize(1);
            assertThat(docs.get(0).getFileName()).isEqualTo(name);
        }

        @ParameterizedTest(name = "{0} ({1}) rejected")
        @CsvSource({
                "virus.exe,   application/pdf",            // bad extension, good MIME
                "report.pdf,  application/octet-stream",   // good extension, bad MIME
                "image.png,   image/png",                  // both bad
                "legacy.doc,  application/msword",         // old Word format not supported
                "archive.zip, application/zip",
                "noextension, text/plain",                 // no dot at all
                "trailingdot., text/plain"                 // empty extension
        })
        @DisplayName("EP - invalid classes -> 400, nothing processed or saved")
        void invalidTypes(String name, String mime) throws Exception {
            Throwable thrown = catchThrowable(() -> documentService.ingestFile(userId, List.of(file(name, mime, "x"))));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class,
                    ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verify(processSingleFileUtil, never()).processSingleFile(any(), any(), any(), any());
            verify(documentRepository, never()).saveAll(anyList());
        }

        @Test
        @DisplayName("null MIME type -> 400")
        void nullContentType() {
            assertThatThrownBy(() -> documentService.ingestFile(userId, List.of(file("a.txt", null, "x"))))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("null original filename -> 400 'Invalid file name'")
        void nullFilename() {
            MultipartFile f = org.mockito.Mockito.mock(MultipartFile.class);
            when(f.getOriginalFilename()).thenReturn(null);

            assertThatThrownBy(() -> documentService.ingestFile(userId, List.of(f)))
                    .isInstanceOf(ApiException.class).hasMessage("Invalid file name");
        }
    }

    @Nested
    @DisplayName("Ingestion flow (Req 10, 11)")
    class Ingestion {

        @Test
        @DisplayName("each file is copied to a temp file with the right extension and handed to the processor")
        void tempFileHandOff() throws Exception {
            documentService.ingestFile(userId, List.of(file("notes.txt", TXT, "hello world")));

            ArgumentCaptor<FileSystemResource> resource = ArgumentCaptor.forClass(FileSystemResource.class);
            ArgumentCaptor<File> temp = ArgumentCaptor.forClass(File.class);
            verify(processSingleFileUtil).processSingleFile(any(), eq(userId), resource.capture(), temp.capture());
            assertThat(temp.getValue().getName()).startsWith("upload-").endsWith(".txt");
            assertThat(Files.readString(temp.getValue().toPath())).isEqualTo("hello world");
            assertThat(resource.getValue().getFile()).isEqualTo(temp.getValue());
        }

        @Test
        @DisplayName("5 files (upper bound) -> 5 processed, saved in one saveAll, returned in order")
        void fiveFiles() throws Exception {
            List<MultipartFile> files = List.of(
                    file("a.pdf", PDF, "a"), file("b.txt", TXT, "b"), file("c.docx", DOCX, "c"),
                    file("d.txt", TXT, "d"), file("e.pdf", PDF, "e"));

            List<Document> docs = documentService.ingestFile(userId, files);

            assertThat(docs).extracting(Document::getFileName).containsExactly("a.pdf", "b.txt", "c.docx", "d.txt", "e.pdf");
            verify(processSingleFileUtil, times(5)).processSingleFile(any(), eq(userId), any(), any());
            verify(documentRepository, times(1)).saveAll(docs);
        }

        @Test
        @DisplayName("unextractable file -> CompletionException wrapping the 422, nothing saved")
        void unprocessableFile_propagates422() throws Exception {
            when(processSingleFileUtil.processSingleFile(any(), eq(userId), any(), any()))
                    .thenReturn(CompletableFuture.failedFuture(
                            new ApiException("empty.pdf contains no extractable text", HttpStatus.UNPROCESSABLE_ENTITY)));

            Throwable thrown = catchThrowable(() -> documentService.ingestFile(userId, List.of(file("empty.pdf", PDF, "x"))));

            assertThat(thrown).isInstanceOf(CompletionException.class).hasCauseInstanceOf(ApiException.class);
            verify(documentRepository, never()).saveAll(anyList());

            // ...and GlobalExceptionHandler unwraps it into a 422 response
            ResponseEntity<Map<String, Object>> res =
                    new GlobalExceptionHandler().handleCompletionException((CompletionException) thrown);
            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            assertThat(res.getBody()).containsEntry("error", "empty.pdf contains no extractable text");
        }

        @Test
        @DisplayName("upload over 10 MB -> MaxUploadSizeExceededException mapped to 413 Payload Too Large")
        void oversizedUpload_413() {
            var res = new GlobalExceptionHandler().handleMaxSizeException(new MaxUploadSizeExceededException(10L * 1024 * 1024));

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
            assertThat(res.getBody()).containsEntry("error", "Payload Too Large");
        }

        @Test
        @Tag("known-defect")
        @DisplayName("DEFECT: an empty (0-byte) supported file must be rejected, not silently skipped")
        void emptyFile_mustBeRejected() {
            // Req 10: "empty uploads ... are rejected". The SUT skips empty files without error, so the
            // request succeeds with "0 documents have been successfully uploaded" (HTTP 201).
            assertThatThrownBy(() -> documentService.ingestFile(userId, List.of(file("empty.txt", TXT, ""))))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @Tag("known-defect")
        @DisplayName("DEFECT: a batch with one invalid file must be rejected BEFORE any file is embedded")
        void mixedBatch_mustValidateAllFilesFirst() throws Exception {
            // Validation is interleaved with (async) processing: good.txt is parsed and embedded into PgVector,
            // then bad.exe throws 400 and no DB row is saved -> orphan embeddings that the user can never delete.
            List<MultipartFile> files = List.of(file("good.txt", TXT, "hello"), file("bad.exe", PDF, "x"));

            assertThatThrownBy(() -> documentService.ingestFile(userId, files)).isInstanceOf(ApiException.class);
            verify(processSingleFileUtil, never()).processSingleFile(any(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("empty file is skipped (current behaviour) - nothing processed")
    void emptyFile_isSkipped() throws Exception {
        List<Document> docs = documentService.ingestFile(userId, List.of(file("empty.txt", TXT, "")));

        assertThat(docs).isEmpty();
        verify(processSingleFileUtil, never()).processSingleFile(any(), any(), any(), any());
    }

    @Nested
    @DisplayName("Listing & retrieval with user isolation (Req 13)")
    class Retrieval {

        @Test
        @DisplayName("findMyDocuments returns the repository page for THIS user and the given Pageable")
        void pagedListing() {
            Pageable pageable = PageRequest.of(1, 2);
            Page<Document> page = new PageImpl<>(List.of(new Document(), new Document()), pageable, 7);
            when(documentRepository.findByUserId(userId, pageable)).thenReturn(page);

            Page<Document> result = documentService.findMyDocuments(userId, pageable);

            assertThat(result).isSameAs(page);
            assertThat(result.getTotalPages()).isEqualTo(4);
            assertThat(result.getNumber()).isEqualTo(1);
        }

        @Test
        @DisplayName("findMyDocument returns an owned document (queried by userId AND id)")
        void ownedDocument() {
            UUID docId = UUID.randomUUID();
            Document doc = new Document(user, "a.pdf", PDF, 3, DocumentStatus.COMPLETED, 10L);
            when(documentRepository.findDocumentByIdAndUserId(userId, docId)).thenReturn(Optional.of(doc));

            assertThat(documentService.findMyDocument(userId, docId)).isSameAs(doc);
        }

        @Test
        @DisplayName("another user's (or a missing) document -> 404, existence not revealed")
        void foreignDocument_404() {
            UUID docId = UUID.randomUUID();
            when(documentRepository.findDocumentByIdAndUserId(userId, docId)).thenReturn(Optional.empty());

            Throwable thrown = catchThrowable(() -> documentService.findMyDocument(userId, docId));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class, ex -> {
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                assertThat(ex.getMessage()).isEqualTo("Document not found or access denied");
            });
        }
    }

    @Nested
    @DisplayName("Deletion with cascading vector removal (Req 14)")
    class Deletion {

        @Test
        @DisplayName("owned document -> embeddings filtered by userId AND fileName removed, then DB row deleted")
        void deleteOwned() {
            UUID docId = UUID.randomUUID();
            Document doc = new Document(user, "a.pdf", PDF, 3, DocumentStatus.COMPLETED, 10L);
            when(documentRepository.findDocumentByIdAndUserId(userId, docId)).thenReturn(Optional.of(doc));

            documentService.findMyDocumentAndDelete(userId, docId);

            ArgumentCaptor<Filter.Expression> filter = ArgumentCaptor.forClass(Filter.Expression.class);
            var order = org.mockito.Mockito.inOrder(vectorStore, documentRepository);
            order.verify(vectorStore).delete(filter.capture());
            order.verify(documentRepository).delete(doc);

            FilterExpressionBuilder b = new FilterExpressionBuilder();
            assertThat(filter.getValue()).isEqualTo(
                    b.and(b.eq("userId", userId.toString()), b.eq("fileName", "a.pdf")).build());
        }

        @Test
        @DisplayName("foreign / missing document -> 404 and NO embeddings or rows deleted")
        void deleteForeign() {
            UUID docId = UUID.randomUUID();
            when(documentRepository.findDocumentByIdAndUserId(userId, docId)).thenReturn(Optional.empty());

            Throwable thrown = catchThrowable(() -> documentService.findMyDocumentAndDelete(userId, docId));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class,
                    ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
            verifyNoInteractions(vectorStore);
            verify(documentRepository, never()).delete(any(Document.class));
        }
    }
}
