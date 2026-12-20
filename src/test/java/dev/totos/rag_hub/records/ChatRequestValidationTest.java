package dev.totos.rag_hub.records;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
@DisplayName("ChatRequest validation - EP & BVA (Req 19)")
class ChatRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void initValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeFactory() {
        factory.close();
    }

    private Set<String> invalidFields(ChatRequest req) {
        return validator.validate(req).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }

    @ParameterizedTest(name = "message = [{0}]")
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    @DisplayName("EP - null, empty, or blank prompt is rejected")
    void blankPrompt_isRejected(String message) {
        assertThat(invalidFields(new ChatRequest(message))).containsExactly("message");
    }

    @ParameterizedTest(name = "length {0} -> valid = {1}")
    @CsvSource({
            "1,   true",
            "2,   true",
            "499, true",
            "500, true",
            "501, false",
            "600, false"
    })
    @DisplayName("BVA - prompt message length boundaries (1..500)")
    void promptLengthBoundaries(int length, boolean expectedValid) {
        String prompt = "a".repeat(length);
        assertThat(invalidFields(new ChatRequest(prompt)).isEmpty()).isEqualTo(expectedValid);
    }

    @Test
    @DisplayName("valid prompt produces no violations")
    void validPrompt_passes() {
        assertThat(invalidFields(new ChatRequest("Summarize my uploaded PDF"))).isEmpty();
    }
}
