package dev.totos.rag_hub.records;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Black-box Equivalence Partitioning &amp; Boundary Value Analysis of the request DTO constraints
 * (Req 1 registration rules, Req 2 login, Req 5 reset password).
 */
@Tag("unit")
@DisplayName("Auth request validation - EP & BVA")
class AuthRequestValidationTest {

    static final String VALID_EMAIL = "mazen@example.com";
    static final String VALID_USERNAME = "mazen";
    static final String VALID_PASSWORD = "Str0ng!Pass";

    static ValidatorFactory factory;
    static Validator validator;

    @BeforeAll
    static void initValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeFactory() {
        factory.close();
    }

    static <T> Set<String> invalidFields(T bean) {
        return validator.validate(bean).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }

    static RegisterRequest register(String email, String username, String password) {
        return new RegisterRequest(email, username, password, password);
    }

    @Nested
    @DisplayName("RegisterRequest (Req 1)")
    class Register {

        @Test
        @DisplayName("a fully valid request has no violations")
        void validRequest() {
            assertThat(invalidFields(register(VALID_EMAIL, VALID_USERNAME, VALID_PASSWORD))).isEmpty();
        }

        @ParameterizedTest(name = "username length {0} -> valid = {1}")
        @CsvSource({
                "2,  false",   // just below lower bound
                "3,  true",    // lower bound
                "4,  true",    // just above lower bound
                "49, true",    // just below upper bound
                "50, true",    // upper bound
                "51, false"    // just above upper bound
        })
        @DisplayName("BVA - username length 3..50")
        void usernameLengthBoundaries(int length, boolean valid) {
            Set<String> fields = invalidFields(register(VALID_EMAIL, "u".repeat(length), VALID_PASSWORD));

            assertThat(fields.contains("username")).isEqualTo(!valid);
        }

        @ParameterizedTest(name = "username = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("EP - null / empty / blank username is rejected")
        void blankUsername(String username) {
            assertThat(invalidFields(register(VALID_EMAIL, username, VALID_PASSWORD))).contains("username");
        }

        @ParameterizedTest(name = "password length {0} -> valid = {1}")
        @CsvSource({"7, false", "8, true", "9, true", "64, true"})
        @DisplayName("BVA - password length >= 8 (composition otherwise valid)")
        void passwordLengthBoundaries(int length, boolean valid) {
            String password = "Aa1!" + "x".repeat(length - 4);

            assertThat(password).hasSize(length);
            assertThat(invalidFields(register(VALID_EMAIL, VALID_USERNAME, password)).contains("password"))
                    .isEqualTo(!valid);
        }

        @ParameterizedTest(name = "[{index}] \"{0}\" ({1})")
        @CsvSource({
                "abcdefg1!,   missing uppercase",
                "ABCDEFG1!,   missing lowercase",
                "Abcdefgh!,   missing digit",
                "Abcdefgh1,   missing special character",
                "'Abc 1!',    too short (6 chars)"
        })
        @DisplayName("EP - each missing password character class is rejected")
        void passwordCompositionClasses(String password, String reason) {
            assertThat(invalidFields(register(VALID_EMAIL, VALID_USERNAME, password)))
                    .as(reason).contains("password", "confirmPassword");
        }

        @ParameterizedTest(name = "special char ''{0}''")
        @ValueSource(strings = {"@", "#", "$", "%", "^", "&", "+", "=", "!", "_"})
        @DisplayName("EP - every special character of the accepted set is valid")
        void acceptedSpecialCharacters(String special) {
            assertThat(invalidFields(register(VALID_EMAIL, VALID_USERNAME, "Abcdef1" + special))).isEmpty();
        }

        @ParameterizedTest(name = "special char ''{0}''")
        @ValueSource(strings = {"*", "-", ".", "?", "~"})
        @Tag("known-defect")
        @DisplayName("DEFECT: common special characters outside @#$%^&+=!_ should also satisfy the rule")
        void otherSpecialCharacters(String special) {
            // Req 1 says "a special character"; the regex only accepts @#$%^&+=!_ so e.g. "Abcdef1*" is refused.
            assertThat(invalidFields(register(VALID_EMAIL, VALID_USERNAME, "Abcdef1" + special))).isEmpty();
        }

        @ParameterizedTest(name = "email = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"plainaddress", "no-at.example.com", "a@b@c.com", "@example.com", "user@"})
        @DisplayName("EP - missing or malformed email is rejected")
        void invalidEmail(String email) {
            assertThat(invalidFields(register(email, VALID_USERNAME, VALID_PASSWORD))).contains("email");
        }

        @Test
        @DisplayName("confirmPassword is validated independently (blank -> violation)")
        void blankConfirmPassword() {
            var request = new RegisterRequest(VALID_EMAIL, VALID_USERNAME, VALID_PASSWORD, "");

            assertThat(invalidFields(request)).containsExactly("confirmPassword");
        }

        @Test
        @DisplayName("mismatching but individually valid passwords pass bean validation (checked by the controller)")
        void mismatchIsNotABeanValidationConcern() {
            var request = new RegisterRequest(VALID_EMAIL, VALID_USERNAME, VALID_PASSWORD, "Other!Pass1");

            assertThat(invalidFields(request)).isEmpty();
        }
    }

    @Nested
    @DisplayName("LoginRequest (Req 2)")
    class Login {

        @Test
        @DisplayName("valid credentials shape -> no violations (strength is NOT re-checked at login)")
        void valid() {
            assertThat(invalidFields(new LoginRequest(VALID_EMAIL, "weak"))).isEmpty();
        }

        @ParameterizedTest(name = "value = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"  "})
        @DisplayName("blank email or password -> violation on that field")
        void blankFields(String value) {
            assertThat(invalidFields(new LoginRequest(value, VALID_PASSWORD))).containsExactly("email");
            assertThat(invalidFields(new LoginRequest(VALID_EMAIL, value))).containsExactly("password");
        }
    }

    @Nested
    @DisplayName("ResetPasswordRecord (Req 5)")
    class ResetPassword {

        @Test
        @DisplayName("strong matching passwords -> no violations")
        void valid() {
            assertThat(invalidFields(new ResetPasswordRecord(VALID_PASSWORD, VALID_PASSWORD))).isEmpty();
        }

        @ParameterizedTest(name = "newPassword = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"Sh0rt!x", "alllower1!", "NoDigits!!", "NoSpecial11"})
        @DisplayName("weak / blank new password -> violation")
        void weakNewPassword(String password) {
            assertThat(invalidFields(new ResetPasswordRecord(password, VALID_PASSWORD))).containsExactly("newPassword");
        }

        @Test
        @DisplayName("weak confirm password -> violation")
        void weakConfirmPassword() {
            assertThat(invalidFields(new ResetPasswordRecord(VALID_PASSWORD, "weak"))).containsExactly("confirmNewPassword");
        }
    }
}
