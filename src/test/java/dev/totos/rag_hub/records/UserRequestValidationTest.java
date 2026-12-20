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
 * Module 2 - User Profile Management.
 * EP &amp; BVA of {@link UserUpdateRecord} and {@link UserPasswordRecord} (Req 7, 8).
 */
@Tag("unit")
@DisplayName("User request validation - EP & BVA")
class UserRequestValidationTest {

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

    @Nested
    @DisplayName("UserUpdateRecord (Req 7)")
    class Update {

        @Test
        @DisplayName("both fields optional: an all-null payload passes bean validation (rejected by the controller)")
        void allNull() {
            assertThat(invalidFields(new UserUpdateRecord(null, null))).isEmpty();
        }

        @ParameterizedTest(name = "username length {0} -> valid = {1}")
        @CsvSource({"2, false", "3, true", "50, true", "51, false"})
        @DisplayName("BVA - username length 3..50")
        void usernameBoundaries(int length, boolean valid) {
            assertThat(invalidFields(new UserUpdateRecord(null, "u".repeat(length))).contains("username"))
                    .isEqualTo(!valid);
        }

        @ParameterizedTest(name = "email = [{0}]")
        @ValueSource(strings = {"plainaddress", "a@b@c.com", "@example.com", "user@"})
        @DisplayName("EP - malformed email rejected")
        void malformedEmail(String email) {
            assertThat(invalidFields(new UserUpdateRecord(email, null))).containsExactly("email");
        }

        @Test
        @DisplayName("EP - empty email passes @Email (blank values are rejected by UserService instead)")
        void emptyEmail_passesBeanValidation() {
            assertThat(invalidFields(new UserUpdateRecord("", null))).isEmpty();
        }

        @Test
        @DisplayName("EP - blank username of length >= 3 passes @Size (rejected by UserService instead)")
        void blankUsername_passesBeanValidation() {
            assertThat(invalidFields(new UserUpdateRecord(null, "   "))).isEmpty();
        }
    }

    @Nested
    @DisplayName("UserPasswordRecord (Req 8)")
    class ChangePassword {

        static final String STRONG = "Str0ng!Pass";

        @Test
        @DisplayName("three strong passwords -> valid")
        void valid() {
            assertThat(invalidFields(new UserPasswordRecord(STRONG, "N3w!Password", "N3w!Password"))).isEmpty();
        }

        @ParameterizedTest(name = "value = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"Sh0rt!x", "nouppercase1!", "NOLOWERCASE1!", "NoDigits!!", "NoSpecial11"})
        @DisplayName("each field rejects blank and weak values")
        void weakValues(String value) {
            assertThat(invalidFields(new UserPasswordRecord(value, STRONG, STRONG))).containsExactly("oldPassword");
            assertThat(invalidFields(new UserPasswordRecord(STRONG, value, STRONG))).containsExactly("newPassword");
            assertThat(invalidFields(new UserPasswordRecord(STRONG, STRONG, value))).containsExactly("confirmNewPassword");
        }

        @ParameterizedTest(name = "length {0} -> valid = {1}")
        @CsvSource({"7, false", "8, true"})
        @DisplayName("BVA - new password minimum length 8")
        void newPasswordLength(int length, boolean valid) {
            String pwd = "Aa1!" + "x".repeat(length - 4);

            assertThat(invalidFields(new UserPasswordRecord(STRONG, pwd, pwd)).isEmpty()).isEqualTo(valid);
        }
    }
}
