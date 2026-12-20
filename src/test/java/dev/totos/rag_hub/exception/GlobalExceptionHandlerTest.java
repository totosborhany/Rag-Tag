package dev.totos.rag_hub.exception;

import dev.totos.rag_hub.records.ErrorResponse;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@Tag("unit")
@DisplayName("GlobalExceptionHandler - Structured Error Responses (Req 24, 25)")
class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler handler;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        handler = new GlobalExceptionHandler();
        request = new MockHttpServletRequest("POST", "/api/v1/conversations");
    }

    @Test
    @DisplayName("ApiException maps to its HTTP status and structured ErrorResponse")
    void handleApiException() {
        ResponseEntity<ErrorResponse> res = handler.handleApiException(
                new ApiException("Sorry you cant delete an answer", HttpStatus.FORBIDDEN), request);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().status()).isEqualTo(403);
        assertThat(res.getBody().error()).isEqualTo("Sorry you cant delete an answer");
        assertThat(res.getBody().path()).isEqualTo("/api/v1/conversations");
        assertThat(res.getBody().timestamp()).isNotNull();
    }

    @Test
    @DisplayName("HttpMessageNotReadableException maps to 400 Bad Request")
    void handleMalformedJson() {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "Malformed", new MockHttpInputMessage("{bad".getBytes(StandardCharsets.UTF_8)));

        ResponseEntity<ErrorResponse> res = handler.handleHttpMessageNotReadable(ex, request);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().error()).isEqualTo("Required request body is missing or malformed JSON");
    }

    @Test
    @DisplayName("MethodArgumentNotValidException maps to 400 with field error map")
    void handleValidationErrors() throws Exception {
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "request");
        bindingResult.addError(new FieldError("request", "title", "title is required"));
        bindingResult.addError(new FieldError("request", "message", "message can't be empty"));

        MethodParameter param = new MethodParameter(
                GlobalExceptionHandlerTest.class.getDeclaredMethod("dummyParam", String.class), 0);
        MethodArgumentNotValidException ex = new MethodArgumentNotValidException(param, bindingResult);

        ResponseEntity<Map<String, Object>> res = handler.handleValidationExceptions(ex);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody()).containsEntry("status", 400).containsEntry("error", "Bad Request");
        @SuppressWarnings("unchecked")
        Map<String, String> fieldErrors = (Map<String, String>) res.getBody().get("errors");
        assertThat(fieldErrors)
                .containsEntry("title", "title is required")
                .containsEntry("message", "message can't be empty");
    }

    @Test
    @DisplayName("CompletionException unwraps ApiException cause and falls back to 500 for unexpected causes")
    void handleCompletionException() {
        CompletionException wrappedApi = new CompletionException(
                new ApiException("scan.pdf contains no extractable text", HttpStatus.UNPROCESSABLE_ENTITY));
        ResponseEntity<Map<String, Object>> apiRes = handler.handleCompletionException(wrappedApi);

        assertThat(apiRes.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(apiRes.getBody()).containsEntry("error", "scan.pdf contains no extractable text");

        CompletionException wrappedUnknown = new CompletionException(new IllegalStateException("boom"));
        ResponseEntity<Map<String, Object>> fallbackRes = handler.handleCompletionException(wrappedUnknown);

        assertThat(fallbackRes.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(fallbackRes.getBody()).containsEntry("error", "An unexpected error occurred during processing");
    }

    @Test
    @DisplayName("MaxUploadSizeExceededException maps to 413 Payload Too Large")
    void handleMaxUploadSize() {
        ResponseEntity<Map<String, String>> res = handler.handleMaxSizeException(
                new MaxUploadSizeExceededException(10L * 1024 * 1024));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(res.getBody()).containsEntry("error", "Payload Too Large");
    }

    @Test
    @DisplayName("RequestNotPermitted (Resilience4j) maps to 429 Too Many Requests with Retry-After: 60")
    void handleRateLimitError() {
        RateLimiter limiter = RateLimiter.ofDefaults("ragLlmLimiter");
        RequestNotPermitted ex = RequestNotPermitted.createRequestNotPermitted(limiter);

        ResponseEntity<ErrorResponse> res = handler.handleRateLimitError(ex, request);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(res.getHeaders().getFirst("Retry-After")).isEqualTo("60");
        assertThat(res.getBody().status()).isEqualTo(429);
        assertThat(res.getBody().error()).contains("Too many requests");
    }

    @Test
    @DisplayName("NoResourceFoundException and MethodArgumentTypeMismatchException return 404")
    void handleNotFoundAndTypeMismatch() throws Exception {
        ResponseEntity<ErrorResponse> notFoundRes = handler.handleNoResourceFoundException(
                new NoResourceFoundException(HttpMethod.GET, "/api/v1/missing"), request);
        assertThat(notFoundRes.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        MethodParameter param = new MethodParameter(
                GlobalExceptionHandlerTest.class.getDeclaredMethod("dummyParam", String.class), 0);
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException(
                "bad-uuid", UUID.class, "id", param, new IllegalArgumentException("bad"));
        ResponseEntity<ErrorResponse> mismatchRes = handler.handleMethodArgumentTypeMismatchException(mismatch, request);
        assertThat(mismatchRes.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("AuthenticationException maps to 401 and unhandled Exception maps to generic 500")
    void handleAuthAndGeneralExceptions() {
        ResponseEntity<ErrorResponse> authRes = handler.handleAuthenticationException(
                new BadCredentialsException("expired"), request);
        assertThat(authRes.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(authRes.getBody().status()).isEqualTo(401);

        ResponseEntity<ErrorResponse> generalRes = handler.handleGeneralException(
                new RuntimeException("secret stack detail"), request);
        assertThat(generalRes.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(generalRes.getBody().error()).isEqualTo("An unexpected internal error occurred.");
        assertThat(generalRes.getBody().error()).doesNotContain("secret stack detail");
    }

    @Test
    @DisplayName("client disconnect exception is handled silently without throwing")
    void handleClientDisconnect() {
        assertThatCode(() -> handler.handleClientDisconnect(new AsyncRequestNotUsableException("closed")))
                .doesNotThrowAnyException();
    }

    @SuppressWarnings("unused")
    private void dummyParam(String value) {
    }
}
