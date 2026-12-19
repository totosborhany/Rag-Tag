package dev.totos.rag_hub.service;

import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.DocumentRepository;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.utils.RedisUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 2 - User Profile Management.
 * Unit tests for {@link UserService} (Req 6, 7, 8, 9).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("UserService - view / update / change password / cascading delete")
class UserServiceTest {

    @Mock UserRepository userRepository;
    @Mock DocumentRepository documentRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock VectorStore vectorStore;
    @Mock RedisUtil redisUtil;

    @InjectMocks UserService userService;

    UUID userId;
    User user;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        user = new User("mazen", "mazen@example.com", "$2a$10$oldHash");
        user.setId(userId);
    }

    static void assertStatus(Throwable thrown, HttpStatus expected) {
        assertThat(thrown).isInstanceOf(ApiException.class);
        assertThat(((ApiException) thrown).getStatus()).isEqualTo(expected);
    }

    @Nested
    @DisplayName("findMe (Req 6)")
    class FindMe {

        @Test
        @DisplayName("existing user is returned")
        void found() {
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThat(userService.findMe(userId)).isSameAs(user);
        }

        @Test
        @DisplayName("unknown user -> 404")
        void notFound() {
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            assertStatus(org.assertj.core.api.Assertions.catchThrowable(() -> userService.findMe(userId)),
                    HttpStatus.NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("updateUser (Req 7)")
    class UpdateUser {

        @BeforeEach
        void userExists() {
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        }

        @Test
        @DisplayName("new free email and username -> both updated and saved")
        void updateBoth() {
            when(userRepository.existsByEmailOrUsername("new@example.com", null)).thenReturn(false);
            when(userRepository.existsByEmailOrUsername(null, "newname")).thenReturn(false);
            when(userRepository.save(user)).thenReturn(user);

            User updated = userService.updateUser(userId, "new@example.com", "newname");

            assertThat(updated.getEmail()).isEqualTo("new@example.com");
            assertThat(updated.getUsername()).isEqualTo("newname");
            verify(userRepository).save(user);
        }

        @Test
        @DisplayName("only email supplied -> username untouched, no username conflict check")
        void updateEmailOnly() {
            when(userRepository.existsByEmailOrUsername("new@example.com", null)).thenReturn(false);
            when(userRepository.save(user)).thenReturn(user);

            userService.updateUser(userId, "new@example.com", null);

            assertThat(user.getEmail()).isEqualTo("new@example.com");
            assertThat(user.getUsername()).isEqualTo("mazen");
            verify(userRepository, never()).existsByEmailOrUsername(isNull(), anyString());
        }

        @Test
        @DisplayName("only username supplied -> email untouched")
        void updateUsernameOnly() {
            when(userRepository.existsByEmailOrUsername(null, "newname")).thenReturn(false);
            when(userRepository.save(user)).thenReturn(user);

            userService.updateUser(userId, null, "newname");

            assertThat(user.getEmail()).isEqualTo("mazen@example.com");
            assertThat(user.getUsername()).isEqualTo("newname");
        }

        @Test
        @DisplayName("re-submitting the CURRENT email / username is not treated as a conflict")
        void unchangedValues_noConflictCheck() {
            when(userRepository.save(user)).thenReturn(user);

            userService.updateUser(userId, "mazen@example.com", "mazen");

            verify(userRepository, never()).existsByEmailOrUsername(any(), any());
            verify(userRepository).save(user);
        }

        @Test
        @DisplayName("email already used by another account -> 409, nothing saved")
        void emailTaken() {
            when(userRepository.existsByEmailOrUsername("taken@example.com", null)).thenReturn(true);

            Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                    () -> userService.updateUser(userId, "taken@example.com", null));

            assertStatus(thrown, HttpStatus.CONFLICT);
            assertThat(thrown).hasMessageContaining("email");
            verify(userRepository, never()).save(any());
            assertThat(user.getEmail()).isEqualTo("mazen@example.com");
        }

        @Test
        @DisplayName("username already used by another account -> 409, nothing saved")
        void usernameTaken() {
            when(userRepository.existsByEmailOrUsername(null, "taken")).thenReturn(true);

            Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                    () -> userService.updateUser(userId, null, "taken"));

            assertStatus(thrown, HttpStatus.CONFLICT);
            assertThat(thrown).hasMessageContaining("username");
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("conflict on username leaves the (valid) email change unapplied - update is atomic")
        void partialConflict_isAtomic() {
            when(userRepository.existsByEmailOrUsername("new@example.com", null)).thenReturn(false);
            when(userRepository.existsByEmailOrUsername(null, "taken")).thenReturn(true);

            assertThatThrownBy(() -> userService.updateUser(userId, "new@example.com", "taken"))
                    .isInstanceOf(ApiException.class);
            assertThat(user.getEmail()).isEqualTo("mazen@example.com");
            verify(userRepository, never()).save(any());
        }

        @ParameterizedTest(name = "email = [{0}]")
        @ValueSource(strings = {"", " ", "   ", "\t"})
        @DisplayName("blank email -> 400")
        void blankEmail(String email) {
            assertStatus(org.assertj.core.api.Assertions.catchThrowable(
                    () -> userService.updateUser(userId, email, null)), HttpStatus.BAD_REQUEST);
            verify(userRepository, never()).save(any());
        }

        @ParameterizedTest(name = "username = [{0}]")
        @ValueSource(strings = {"", " ", "   "})
        @DisplayName("blank username -> 400")
        void blankUsername(String username) {
            assertStatus(org.assertj.core.api.Assertions.catchThrowable(
                    () -> userService.updateUser(userId, null, username)), HttpStatus.BAD_REQUEST);
            verify(userRepository, never()).save(any());
        }
    }

    @Test
    @DisplayName("updateUser on a non-existent account -> ApiException, nothing saved")
    void updateUser_unknownUser() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.updateUser(userId, "a@b.com", null))
                .isInstanceOf(ApiException.class);
        verify(userRepository, never()).save(any());
    }

    @Nested
    @DisplayName("updateUserPassword (Req 8)")
    class ChangePassword {

        @Test
        @DisplayName("correct old password + matching new -> re-hashed, saved, refresh token invalidated")
        void success() {
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("Old!Pass1", "$2a$10$oldHash")).thenReturn(true);
            when(passwordEncoder.encode("N3w!Password")).thenReturn("$2a$10$newHash");

            userService.updateUserPassword(userId, "Old!Pass1", "N3w!Password", "N3w!Password");

            assertThat(user.getPasswordHash()).isEqualTo("$2a$10$newHash");
            verify(userRepository).save(user);
            verify(redisUtil).deleteFromRedis("refreshToken", userId, null);
        }

        @Test
        @DisplayName("wrong current password -> 400, password and session untouched")
        void wrongOldPassword() {
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("Wrong!Pass1", "$2a$10$oldHash")).thenReturn(false);

            assertStatus(org.assertj.core.api.Assertions.catchThrowable(() ->
                    userService.updateUserPassword(userId, "Wrong!Pass1", "N3w!Password", "N3w!Password")),
                    HttpStatus.BAD_REQUEST);
            assertThat(user.getPasswordHash()).isEqualTo("$2a$10$oldHash");
            verify(userRepository, never()).save(any());
            verifyNoInteractions(redisUtil);
        }

        @Test
        @DisplayName("new != confirm -> 400, password and session untouched")
        void mismatch() {
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("Old!Pass1", "$2a$10$oldHash")).thenReturn(true);

            assertStatus(org.assertj.core.api.Assertions.catchThrowable(() ->
                    userService.updateUserPassword(userId, "Old!Pass1", "N3w!Password", "N3w!Passw0rd")),
                    HttpStatus.BAD_REQUEST);
            verify(passwordEncoder, never()).encode(any());
            verify(userRepository, never()).save(any());
            verifyNoInteractions(redisUtil);
        }

        @Test
        @DisplayName("unknown user -> ApiException")
        void unknownUser() {
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.updateUserPassword(userId, "a", "b", "b"))
                    .isInstanceOf(ApiException.class);
            verifyNoInteractions(passwordEncoder, redisUtil);
        }
    }

    @Nested
    @DisplayName("deleteMe - cascading deletion (Req 9)")
    class DeleteMe {

        @Test
        @DisplayName("existing user -> DB row, documents, vector embeddings and refresh token all removed")
        void cascade() {
            when(userRepository.existsById(userId)).thenReturn(true);

            userService.deleteMe(userId);

            verify(userRepository).deleteById(userId);
            verify(documentRepository).deleteByUserId(userId);
            verify(redisUtil).deleteFromRedis("refreshToken", userId, null);

            ArgumentCaptor<Filter.Expression> filter = ArgumentCaptor.forClass(Filter.Expression.class);
            verify(vectorStore).delete(filter.capture());
            Filter.Expression expected = new FilterExpressionBuilder().eq("userId", userId.toString()).build();
            assertThat(filter.getValue()).as("vector filter must target ONLY this user's embeddings").isEqualTo(expected);
        }

        @Test
        @DisplayName("unknown / already deleted user -> 404 and nothing is deleted")
        void unknownUser() {
            when(userRepository.existsById(userId)).thenReturn(false);

            assertStatus(org.assertj.core.api.Assertions.catchThrowable(() -> userService.deleteMe(userId)),
                    HttpStatus.NOT_FOUND);
            verify(userRepository, never()).deleteById(any());
            verifyNoInteractions(vectorStore, redisUtil, documentRepository);
        }
    }
}
