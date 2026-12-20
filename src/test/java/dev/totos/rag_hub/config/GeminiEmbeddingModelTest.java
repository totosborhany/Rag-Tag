package dev.totos.rag_hub.config;

import dev.totos.rag_hub.config.GeminiEmbeddingConfig.GeminiEmbeddingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * White-box tests for the custom Gemini embedding client used by document ingestion (Req 11)
 * and the semantic cache (Req 20). The real {@link RestClient} is swapped for one bound to
 * {@link MockRestServiceServer}, so no network call to Google is made.
 */
@Tag("unit")
@DisplayName("GeminiEmbeddingModel - Gemini embedContent HTTP contract (Req 11, 20)")
class GeminiEmbeddingModelTest {

    private static final String API_KEY = "test-key-123";
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:embedContent?key=" + API_KEY;

    private GeminiEmbeddingModel model;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        model = new GeminiEmbeddingModel(API_KEY);
        ReflectionTestUtils.setField(model, "restClient", builder.build());
    }

    @AfterEach
    void verifyServer() {
        server.verify();
    }

    private static String embeddingJson(double... values) {
        StringBuilder sb = new StringBuilder("{\"embedding\":{\"values\":[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(values[i]);
        }
        return sb.append("]}}").toString();
    }

    @Test
    @DisplayName("config bean exposes a GeminiEmbeddingModel built from the configured API key")
    void configBean_returnsGeminiModel() {
        GeminiEmbeddingConfig config = new GeminiEmbeddingConfig();
        ReflectionTestUtils.setField(config, "apiKey", API_KEY);

        EmbeddingModel bean = config.embeddingModel();

        assertThat(bean).isInstanceOf(GeminiEmbeddingModel.class);
        assertThat(ReflectionTestUtils.getField(bean, "apiKey")).isEqualTo(API_KEY);
        server.reset(); // no HTTP expected for this case
    }

    @Test
    @DisplayName("POSTs model, content.parts[0].text and outputDimensionality=768 to the embedContent endpoint with the API key")
    void call_sendsExpectedRequestBody() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.model").value("models/gemini-embedding-001"))
                .andExpect(jsonPath("$.content.parts[0].text").value("What is RAG?"))
                .andExpect(jsonPath("$.outputDimensionality").value(768))
                .andRespond(withSuccess(embeddingJson(0.25, -0.5, 1.0), MediaType.APPLICATION_JSON));

        EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("What is RAG?"), null));

        assertThat(response.getResults()).hasSize(1);
        assertThat(response.getResults().get(0).getOutput()).containsExactly(0.25f, -0.5f, 1.0f);
        assertThat(response.getResults().get(0).getIndex()).isZero();
    }

    @Test
    @DisplayName("issues one request per instruction and preserves the input order as embedding index")
    void call_multipleInstructions_oneRequestEach_indexed() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonPath("$.content.parts[0].text").value("chunk-0"))
                .andRespond(withSuccess(embeddingJson(0.1), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonPath("$.content.parts[0].text").value("chunk-1"))
                .andRespond(withSuccess(embeddingJson(0.2), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonPath("$.content.parts[0].text").value("chunk-2"))
                .andRespond(withSuccess(embeddingJson(0.3), MediaType.APPLICATION_JSON));

        EmbeddingResponse response = model.call(
                new EmbeddingRequest(List.of("chunk-0", "chunk-1", "chunk-2"), null));

        assertThat(response.getResults()).extracting(e -> e.getIndex()).containsExactly(0, 1, 2);
        assertThat(response.getResults()).extracting(e -> e.getOutput()[0]).containsExactly(0.1f, 0.2f, 0.3f);
    }

    @Test
    @DisplayName("a response without an 'embedding' key is skipped instead of failing the whole batch")
    void call_responseWithoutEmbedding_isSkipped() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("{\"error\":\"quota\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(embeddingJson(0.9, 0.8), MediaType.APPLICATION_JSON));

        EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("a", "b"), null));

        assertThat(response.getResults()).hasSize(1);
        assertThat(response.getResults().get(0).getIndex()).isEqualTo(1);
        assertThat(response.getResults().get(0).getOutput()).containsExactly(0.9f, 0.8f);
    }

    @Test
    @DisplayName("an empty instruction list makes no HTTP call and returns no embeddings")
    void call_emptyInstructions_noHttp() {
        EmbeddingResponse response = model.call(new EmbeddingRequest(List.of(), null));

        assertThat(response.getResults()).isEmpty();
    }

    @Test
    @DisplayName("embed(Document) embeds the document's formatted content")
    void embedDocument_usesFormattedContent() {
        Document doc = new Document("Spring AI chunk text");
        server.expect(requestTo(ENDPOINT))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(doc.getFormattedContent()
                        .replace("\n", "\\n"))))
                .andRespond(withSuccess(embeddingJson(0.5, 0.5), MediaType.APPLICATION_JSON));

        float[] vector = model.embed(doc);

        assertThat(vector).containsExactly(0.5f, 0.5f);
    }

    @Test
    @DisplayName("HTTP 5xx from Gemini propagates as HttpServerErrorException (no silent empty vector)")
    void call_serverError_propagates() {
        server.expect(requestTo(ENDPOINT)).andRespond(withServerError());

        assertThatThrownBy(() -> model.call(new EmbeddingRequest(List.of("x"), null)))
                .isInstanceOf(HttpServerErrorException.class);
    }
}
