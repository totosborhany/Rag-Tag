package dev.totos.rag_hub.service;

import dev.totos.rag_hub.config.SecurityConfig;
import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.repository.UserRepository;
import dev.totos.rag_hub.utils.RedisUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Unit tests for {@link authService} (Req. 1, 2, 5).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("authService - registration, login & password-reset lifecycle")
class AuthServiceTest {

    @Mock UserRepository userRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock EmailService emailService;
    @Mock JwtService jwtService;
    @Mock RedisUtil redisUtil;

    @InjectMocks authService authService;

    UUID userId;
    User user;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        user = new User("mazen", "mazen@example.com", "$2a$10$storedHash");
        user.setId(userId);
    }

    @Nested
    @DisplayName("Registration (Req 1)")
    class Registration {

        @Test
        @DisplayName("checkUserExists delegates to the email-OR-username repository query")
        void checkUserExists_delegates() {
            when(userRepository.existsByEmailOrUsername("a@b.com", "alice")).thenReturn(true);
            when(userRepository.existsByEmailOrUsername("c@d.com", "carol")).thenReturn(false);

            assertThat(authService.checkUserExists("a@b.com", "alice")).isTrue();
            assertThat(authService.checkUserExists("c@d.com", "carol")).isFalse();
        }

        @Test
        @DisplayName("createUser stores the BCrypt hash, never the raw password")
        void createUser_hashesPassword() {
            when(passwordEncoder.encode("Str0ng!Pass")).thenReturn("$2a$10$hashed");
            when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

            User created = authService.createUser("mazen", "mazen@example.com", "Str0ng!Pass");

            ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(saved.capture());
            assertThat(saved.getValue().getPasswordHash()).isEqualTo("$2a$10$hashed").isNotEqualTo("Str0ng!Pass");
            assertThat(saved.getValue().getUsername()).isEqualTo("mazen");
            assertThat(saved.getValue().getEmail()).isEqualTo("mazen@example.com");
            assertThat(created).isSameAs(saved.getValue());
        }
    }

    @Nested
    @DisplayName("Login (Req 2)")
    class Login {

        @Test
        @DisplayName("valid credentials return the user")
        void login_success() {
            when(userRepository.findByEmail("mazen@example.com")).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("Str0ng!Pass", user.getPasswordHash())).thenReturn(true);

            assertThat(authService.Login("mazen@example.com", "Str0ng!Pass")).isSameAs(user);
        }

        @Test
        @DisplayName("unknown email -> 401 with the generic message")
        void login_unknownEmail() {
            when(userRepository.findByEmail("ghost@example.com")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.Login("ghost@example.com", "whatever"))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                        assertThat(ex.getMessage()).isEqualTo("Invalid email or password");
                    });
            verify(passwordEncoder, never()).matches(any(), any());
        }

        @Test
        @DisplayName("wrong password -> 401 with the SAME generic message (no account enumeration)")
        void login_wrongPassword() {
            when(userRepository.findByEmail("mazen@example.com")).thenReturn(Optional.of(user));
            when(passwordEncoder.matches("wrong", user.getPasswordHash())).thenReturn(false);

            assertThatThrownBy(() -> authService.Login("mazen@example.com", "wrong"))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                        assertThat(ex.getMessage()).isEqualTo("Invalid email or password");
                    });
        }
    }

    @Nested
    @DisplayName("Forgot password (Req 5)")
    class ForgotPassword {

        @Test
        @DisplayName("known email -> UUID reset token stored in Redis and e-mailed inside the reset URL")
        void forgotPassword_knownEmail() {
            when(userRepository.findByEmail("mazen@example.com")).thenReturn(Optional.of(user));

            authService.processForgotPassword("mazen@example.com");

            ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
            verify(redisUtil).saveResetTokenToredis(eq(userId), token.capture());
            assertThat(UUID.fromString(token.getValue())).isNotNull();

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendSimpleEmail(eq("mazen@example.com"), anyString(), body.capture());
            assertThat(body.getValue()).contains("/api/v1/auth/reset-password?token=" + token.getValue());
        }

        @Test
        @DisplayName("each request generates a new, unpredictable token")
        void forgotPassword_tokensAreUnique() {
            when(userRepository.findByEmail("mazen@example.com")).thenReturn(Optional.of(user));

            authService.processForgotPassword("mazen@example.com");
            authService.processForgotPassword("mazen@example.com");

            ArgumentCaptor<String> tokens = ArgumentCaptor.forClass(String.class);
            verify(redisUtil, org.mockito.Mockito.times(2)).saveResetTokenToredis(eq(userId), tokens.capture());
            assertThat(tokens.getAllValues().get(0)).isNotEqualTo(tokens.getAllValues().get(1));
        }

        @Test
        @DisplayName("unknown email -> silently does nothing (no token, no e-mail)")
        void forgotPassword_unknownEmail() {
            when(userRepository.findByEmail("ghost@example.com")).thenReturn(Optional.empty());

            authService.processForgotPassword("ghost@example.com");

            verifyNoInteractions(redisUtil, emailService);
        }
    }

    @Nested
    @DisplayName("Reset password (Req 5)")
    class ResetPassword {

        @Test
        @DisplayName("valid token -> password re-hashed, reset token consumed, refresh token revoked")
        void resetPassword_success() {
            when(redisUtil.getResetTokenFromredis("tok")).thenReturn(userId.toString());
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(passwordEncoder.encode("N3w!Password")).thenReturn("$2a$10$newHash");

            authService.processResetPassword("tok", "N3w!Password", "N3w!Password");

            var order = inOrder(redisUtil, userRepository);
            order.verify(redisUtil).deleteFromRedis("resetToken", null, "tok");
            order.verify(redisUtil).deleteFromRedis("refreshToken", userId, null);
            order.verify(userRepository).save(user);
            assertThat(user.getPasswordHash()).isEqualTo("$2a$10$newHash");
        }

        @Test
        @DisplayName("unknown / expired token -> BadCredentialsException, nothing changes")
        void resetPassword_unknownToken() {
            when(redisUtil.getResetTokenFromredis("expired")).thenReturn(null);

            assertThatThrownBy(() -> authService.processResetPassword("expired", "N3w!Password", "N3w!Password"))
                    .isInstanceOf(BadCredentialsException.class)
                    .hasMessage("Token expired or invalid");
            verify(userRepository, never()).save(any());
            verify(redisUtil, never()).deleteFromRedis(any(), any(), any());
        }

        @Test
        @DisplayName("token pointing to a deleted user -> BadCredentialsException")
        void resetPassword_userDeleted() {
            when(redisUtil.getResetTokenFromredis("tok")).thenReturn(userId.toString());
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.processResetPassword("tok", "N3w!Password", "N3w!Password"))
                    .isInstanceOf(BadCredentialsException.class);
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("new / confirm mismatch -> 400, token NOT consumed so the user can retry")
        void resetPassword_mismatch() {
            when(redisUtil.getResetTokenFromredis("tok")).thenReturn(userId.toString());
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> authService.processResetPassword("tok", "N3w!Password", "Other!Pass1"))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verify(redisUtil, never()).deleteFromRedis(any(), any(), any());
            verify(userRepository, never()).save(any());
            assertThat(user.getPasswordHash()).isEqualTo("$2a$10$storedHash");
        }
    }

    /**
     * State-transition testing of the password-reset token: ISSUED -> CONSUMED and ISSUED -> EXPIRED.
     * Redis is replaced by an in-memory map so the whole forgot -> reset flow runs end to end.
     */
    @Nested
    @DisplayName("State transitions: reset token issued -> consumed / expired")
    class ResetTokenLifecycle {

        final Map<String, String> fakeRedis = new HashMap<>();

        @BeforeEach
        void wireFakeRedis() {
            lenient().doAnswer(inv -> fakeRedis.put("resetToken:" + inv.getArgument(1), inv.getArgument(0).toString()))
                    .when(redisUtil).saveResetTokenToredis(any(UUID.class), anyString());
            lenient().when(redisUtil.getResetTokenFromredis(anyString()))
                    .thenAnswer(inv -> fakeRedis.get("resetToken:" + inv.getArgument(0)));
            lenient().doAnswer(inv -> fakeRedis.remove("resetToken:" + inv.getArgument(2)))
                    .when(redisUtil).deleteFromRedis(eq("resetToken"), isNull(), anyString());
            lenient().doAnswer(inv -> fakeRedis.remove("refreshToken:" + inv.getArgument(1)))
                    .when(redisUtil).deleteFromRedis(eq("refreshToken"), any(UUID.class), isNull());

            lenient().when(userRepository.findByEmail("mazen@example.com")).thenReturn(Optional.of(user));
            lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            lenient().when(passwordEncoder.encode(anyString())).thenAnswer(inv -> "hash(" + inv.getArgument(0) + ")");
        }

        String issueTokenViaEmail() {
            authService.processForgotPassword("mazen@example.com");
            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendSimpleEmail(anyString(), anyString(), body.capture());
            Matcher m = Pattern.compile("token=([0-9a-f-]{36})").matcher(body.getValue());
            assertThat(m.find()).isTrue();
            return m.group(1);
        }

        @Test
        @DisplayName("ISSUED -> CONSUMED: first use succeeds, replaying the same token is rejected")
        void tokenIsSingleUse() {
            fakeRedis.put("refreshToken:" + userId, "active-refresh-token");
            String token = issueTokenViaEmail();
            assertThat(fakeRedis).containsKey("resetToken:" + token);

            authService.processResetPassword(token, "N3w!Password", "N3w!Password");

            assertThat(user.getPasswordHash()).isEqualTo("hash(N3w!Password)");
            assertThat(fakeRedis).doesNotContainKey("resetToken:" + token)
                    .as("active refresh session must be invalidated").doesNotContainKey("refreshToken:" + userId);

            assertThatThrownBy(() -> authService.processResetPassword(token, "An0ther!Pass", "An0ther!Pass"))
                    .isInstanceOf(BadCredentialsException.class);
            assertThat(user.getPasswordHash()).isEqualTo("hash(N3w!Password)");
        }

        @Test
        @DisplayName("ISSUED -> EXPIRED: once Redis evicts the key (15-min TTL) the token is rejected")
        void expiredTokenIsRejected() {
            String token = issueTokenViaEmail();

            fakeRedis.remove("resetToken:" + token); // TTL elapsed

            assertThatThrownBy(() -> authService.processResetPassword(token, "N3w!Password", "N3w!Password"))
                    .isInstanceOf(BadCredentialsException.class);
            assertThat(user.getPasswordHash()).isEqualTo("$2a$10$storedHash");
        }

        @Test
        @DisplayName("a newer reset request does not break the older, still-valid token")
        void twoIssuedTokens_bothUsableUntilConsumed() {
            authService.processForgotPassword("mazen@example.com");
            authService.processForgotPassword("mazen@example.com");
            ArgumentCaptor<String> tokens = ArgumentCaptor.forClass(String.class);
            verify(redisUtil, org.mockito.Mockito.times(2)).saveResetTokenToredis(eq(userId), tokens.capture());

            authService.processResetPassword(tokens.getAllValues().get(0), "N3w!Password", "N3w!Password");

            assertThat(fakeRedis).doesNotContainKey("resetToken:" + tokens.getAllValues().get(0))
                    .containsKey("resetToken:" + tokens.getAllValues().get(1));
        }
    }

    @Nested
    @DisplayName("BCrypt password encoder bean (SecurityConfig)")
    class BCryptEncoder {

        final PasswordEncoder bcrypt = new SecurityConfig(null, null, null).passwordEncoder();

        @Test
        @DisplayName("hash is a salted $2a$ BCrypt string that matches only the original password")
        void bcryptHashing() {
            String hash1 = bcrypt.encode("Str0ng!Pass");
            String hash2 = bcrypt.encode("Str0ng!Pass");

            assertThat(hash1).startsWith("$2a$10$").hasSize(60).isNotEqualTo("Str0ng!Pass");
            assertThat(hash1).as("random salt").isNotEqualTo(hash2);
            assertThat(bcrypt.matches("Str0ng!Pass", hash1)).isTrue();
            assertThat(bcrypt.matches("str0ng!Pass", hash1)).isFalse();
        }
    }
}
