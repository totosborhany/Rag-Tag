package dev.totos.rag_hub.utils;

import dev.totos.rag_hub.entity.Document;
import dev.totos.rag_hub.entity.DocumentStatus;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.UserRepository;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Module 3 - Document Ingestion Pipeline.
 * Unit tests for {@link ProcessSingleFileUtil} (Req 11) using the REAL Apache Tika reader and the REAL
 * TokenTextSplitter; only the VectorStore (embedding + PgVector) and the UserRepository are mocked.
 * The method is annotated @Async but is called directly here, so it runs synchronously.
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("ProcessSingleFileUtil - Tika parsing, chunking, metadata tagging & temp-file cleanup")
class ProcessSingleFileUtilTest {

    static final String TXT = "text/plain";
    static final String PDF = "application/pdf";
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    static final String SENTENCE = "Software verification checks that the product is built right. ";

    @Mock UserRepository userRepository;
    @Mock VectorStore vectorStore;

    @TempDir Path tempDir;

    ProcessSingleFileUtil util;
    UUID userId;
    User user;

    @BeforeEach
    void setUp() {
        util = new ProcessSingleFileUtil(userRepository, vectorStore);
        userId = UUID.randomUUID();
        user = new User("mazen", "mazen@example.com", "hash");
        user.setId(userId);
        lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
    }

    // ---------- fixture builders ----------

    File txtFile(String content) throws IOException {
        Path p = Files.createTempFile(tempDir, "upload-", ".txt");
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p.toFile();
    }

    File docxFile(String paragraph) throws IOException {
        Path p = Files.createTempFile(tempDir, "upload-", ".docx");
        try (XWPFDocument doc = new XWPFDocument(); OutputStream out = Files.newOutputStream(p)) {
            doc.createParagraph().createRun().setText(paragraph);
            doc.write(out);
        }
        return p.toFile();
    }

    File pdfFile(String line) throws IOException {
        Path p = Files.createTempFile(tempDir, "upload-", ".pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            if (line != null) {
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(line);
                    cs.endText();
                }
            }
            doc.save(p.toFile());
        }
        return p.toFile();
    }

    MockMultipartFile upload(String name, String mime, File onDisk) throws IOException {
        return new MockMultipartFile("file", name, mime, Files.readAllBytes(onDisk.toPath()));
    }

    Document process(String name, String mime, File onDisk) throws Exception {
        CompletableFuture<Document> future =
                util.processSingleFile(upload(name, mime, onDisk), userId, new FileSystemResource(onDisk), onDisk);
        assertThat(future).isCompleted();
        return future.join();
    }

    @SuppressWarnings("unchecked")
    List<org.springframework.ai.document.Document> capturedChunks() {
        ArgumentCaptor<List<org.springframework.ai.document.Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        return captor.getValue();
    }

    // ---------- tests ----------

    @Nested
    @DisplayName("Successful ingestion of each supported format")
    class SupportedFormats {

        @Test
        @DisplayName(".txt -> chunks embedded, Document entity describes the upload")
        void txt() throws Exception {
            File f = txtFile(SENTENCE.repeat(5));
            long sizeOnDisk = f.length();

            Document doc = process("notes.txt", TXT, f);

            List<org.springframework.ai.document.Document> chunks = capturedChunks();
            assertThat(chunks).isNotEmpty();
            assertThat(chunks.get(0).getText()).contains("Software verification");
            assertThat(doc.getFileName()).isEqualTo("notes.txt");
            assertThat(doc.getFileType()).isEqualTo(TXT);
            assertThat(doc.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
            assertThat(doc.getChunksCount()).isEqualTo(chunks.size());
            assertThat(doc.getFileSize()).isEqualTo(sizeOnDisk).isPositive();
            assertThat(doc.getUser()).isSameAs(user);
        }

        @Test
        @DisplayName(".docx -> text extracted by Tika (POI) and embedded")
        void docx() throws Exception {
            Document doc = process("thesis.docx", DOCX, docxFile(SENTENCE.repeat(3)));

            assertThat(capturedChunks()).anySatisfy(c -> assertThat(c.getText()).contains("built right"));
            assertThat(doc.getFileType()).isEqualTo(DOCX);
        }

        @Test
        @DisplayName(".pdf -> text extracted by Tika (PDFBox) and embedded")
        void pdf() throws Exception {
            Document doc = process("report.pdf", PDF, pdfFile("Validation checks that the right product is built."));

            assertThat(capturedChunks()).anySatisfy(c -> assertThat(c.getText()).contains("right product"));
            assertThat(doc.getFileType()).isEqualTo(PDF);
        }
    }

    @Test
    @DisplayName("every chunk is tagged with userId, fileName and type=NORMAL (user isolation & cache separation)")
    void metadataTagging() throws Exception {
        process("notes.txt", TXT, txtFile(SENTENCE.repeat(400)));

        assertThat(capturedChunks()).allSatisfy(chunk -> assertThat(chunk.getMetadata())
                .containsEntry("userId", userId.toString())
                .containsEntry("fileName", "notes.txt")
                .containsEntry("type", "NORMAL"));
    }

    @Test
    @DisplayName("long text is fully preserved in what is embedded; chunksCount matches the embedded list")
    void longText_isFullyEmbedded() throws Exception {
        String text = SENTENCE.repeat(400);
        Document doc = process("big.txt", TXT, txtFile(text));

        List<org.springframework.ai.document.Document> chunks = capturedChunks();
        assertThat(doc.getChunksCount()).isEqualTo(chunks.size());
        String embedded = String.join(" ", chunks.stream().map(org.springframework.ai.document.Document::getText).toList());
        assertThat(embedded.split("Software verification", -1)).hasSize(401);
    }

    @Test
    @DisplayName("a ~4,400-token text is split into several <=500-token chunks (regression for D5)")
    void longText_isChunked() throws Exception {
        // Req 11 "split into token chunks". Spring AI 1.0.0-M6's TokenTextSplitter.Builder does not initialise
        // its fields, so with only withChunkSize/withMinChunkSizeChars set, maxNumChunks == 0: the split loop never
        // runs and the WHOLE document is emitted as one chunk (embedding models truncate / reject such input).
        Document doc = process("big.txt", TXT, txtFile(SENTENCE.repeat(400))); // ~4,400 tokens

        List<org.springframework.ai.document.Document> chunks = capturedChunks();
        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(doc.getChunksCount()).isEqualTo(chunks.size());
        assertThat(String.join("", chunks.stream().map(org.springframework.ai.document.Document::getText).toList()))
                .contains("Software verification");
    }

    @Nested
    @DisplayName("Unextractable content -> 422 (Req 11)")
    class NoText {

        @ParameterizedTest(name = "content = [{0}]")
        @ValueSource(strings = {" ", "   ", "\n\n\t  \n"})
        @DisplayName(".txt that is whitespace-only")
        void blankTxt(String content) throws Exception {
            File f = txtFile(content);

            Throwable thrown = catchThrowable(() -> process("blank.txt", TXT, f));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class, ex -> {
                assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(ex.getMessage()).isEqualTo("blank.txt contains no extractable text");
            });
            verify(vectorStore, never()).add(anyList());
            assertThat(f).as("temp file must be cleaned up on failure").doesNotExist();
        }

        @Test
        @DisplayName("0-byte file: Tika refuses it (ZeroByteFileException) - DocumentService must filter these out first")
        void zeroByteFile() throws Exception {
            File f = txtFile("");

            Throwable thrown = catchThrowable(() -> process("empty.txt", TXT, f));

            assertThat(thrown).hasRootCauseInstanceOf(org.apache.tika.exception.ZeroByteFileException.class);
            verify(vectorStore, never()).add(anyList());
            assertThat(f).doesNotExist();
        }

        @Test
        @DisplayName("PDF with a blank page (e.g. scanned image, no text layer)")
        void blankPdf() throws Exception {
            File f = pdfFile(null);

            Throwable thrown = catchThrowable(() -> process("scan.pdf", PDF, f));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class,
                    ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
            verify(vectorStore, never()).add(anyList());
            assertThat(f).doesNotExist();
        }
    }

    @Nested
    @DisplayName("Temp-file cleanup (finally block)")
    class Cleanup {

        @Test
        @DisplayName("deleted after a successful ingestion")
        void deletedOnSuccess() throws Exception {
            File f = txtFile(SENTENCE);

            process("notes.txt", TXT, f);

            assertThat(f).doesNotExist();
        }

        @Test
        @DisplayName("deleted when the owning user no longer exists (400) - and nothing is embedded")
        void deletedWhenUserMissing() throws Exception {
            File f = txtFile(SENTENCE);
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            Throwable thrown = catchThrowable(() -> process("notes.txt", TXT, f));

            assertThat(thrown).isInstanceOfSatisfying(ApiException.class,
                    ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verify(vectorStore, never()).add(anyList());
            assertThat(f).doesNotExist();
        }

        @Test
        @DisplayName("deleted when the vector store / embedding API fails, and the error propagates")
        void deletedWhenVectorStoreFails() throws Exception {
            File f = txtFile(SENTENCE);
            org.mockito.Mockito.doThrow(new RuntimeException("embedding API down")).when(vectorStore).add(anyList());

            Throwable thrown = catchThrowable(() -> process("notes.txt", TXT, f));

            assertThat(thrown).hasMessage("embedding API down");
            assertThat(f).doesNotExist();
        }

        @Test
        @DisplayName("a temp file that is already gone is tolerated (no delete attempted, no error)")
        void tempFileAlreadyDeleted() throws Exception {
            File source = txtFile(SENTENCE);
            File alreadyGone = tempDir.resolve("vanished.tmp").toFile();

            CompletableFuture<Document> future =
                    util.processSingleFile(upload("notes.txt", TXT, source), userId, new FileSystemResource(source), alreadyGone);

            assertThat(future.join().getFileName()).isEqualTo("notes.txt");
            assertThat(alreadyGone).doesNotExist();
        }

        @Test
        @DisplayName("a null temp-file reference is tolerated")
        void nullTempFile() throws Exception {
            File f = txtFile(SENTENCE);

            CompletableFuture<Document> future =
                    util.processSingleFile(upload("notes.txt", TXT, f), userId, new FileSystemResource(f), null);

            assertThat(future.join().getFileName()).isEqualTo("notes.txt");
            assertThat(f).as("not ours to delete").exists();
        }
    }
}
