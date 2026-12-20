package dev.totos.rag_hub.controllers;

import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.records.LoginRequest;
import dev.totos.rag_hub.records.RegisterRequest;
import dev.totos.rag_hub.records.ResetPasswordRecord;
import dev.totos.rag_hub.records.SavedUser;
import dev.totos.rag_hub.service.JwtService;
import dev.totos.rag_hub.service.authService;
import dev.totos.rag_hub.utils.CookieUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Unit tests for {@link AuthController} (Req 1-5). The controller is invoked directly (no Spring context);
 * services are mocked, the real {@link CookieUtils} is used so cookie flags are verified end-to-end.
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthController - register / login / refresh / logout / forgot / reset")
class AuthControllerTest {

    static final String PASSWORD = "Str0ng!Pass";

    @Mock authService authService;
    @Mock JwtService jwtService;

    AuthController controller;
    MockHttpServletResponse response;
    UUID userId;
    User user;

    @BeforeEach
    void setUp() {
        controller = new AuthController(authService, jwtService, new CookieUtils());
        response = new MockHttpServletResponse();
        userId = UUID.randomUUID();
        user = new User("mazen", "mazen@example.com", "$2a$10$hash");
        user.setId(userId);
        user.setCreatedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
    }

    void stubTokenIssuing(String access, String refresh) {
        when(jwtService.generateAccessToken(userId)).thenReturn(access);
        when(jwtService.generateRefreshToken(userId)).thenReturn(refresh);
    }

    List<String> setCookies() {
        return response.getHeaders(HttpHeaders.SET_COOKIE);
    }

    void assertAuthCookiesIssued(String access, String refresh) {
        assertThat(setCookies()).hasSize(2);
        assertThat(setCookies().get(0)).startsWith("accessToken=" + access)
                .contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/");
        assertThat(setCookies().get(1)).startsWith("refreshToken=" + refresh)
                .contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth/refresh");
    }

    static Principal principalOf(UUID id) {
        return new UsernamePasswordAuthenticationToken(id.toString(), null, List.of());
    }

    @Nested
    @DisplayName("POST /register (Req 1)")
    class Register {

        RegisterRequest request(String password, String confirm) {
            return new RegisterRequest("mazen@example.com", "mazen", password, confirm);
        }

        @Test
        @DisplayName("success -> 201, user DTO, both cookies issued, refresh token persisted in Redis")
        void register_success() {
            when(authService.checkUserExists("mazen@example.com", "mazen")).thenReturn(false);
            when(authService.createUser("mazen", "mazen@example.com", PASSWORD)).thenReturn(user);
            stubTokenIssuing("acc", "ref");

            ResponseEntity<Map<String, Object>> res = controller.register(request(PASSWORD, PASSWORD), response);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(res.getBody()).containsEntry("message", "User registered successfully!");
            SavedUser dto = (SavedUser) res.getBody().get("user");
            assertThat(dto.id()).isEqualTo(userId);
            assertThat(dto.username()).isEqualTo("mazen");
            assertThat(dto.email()).isEqualTo("mazen@example.com");
            assertThat(dto.createdat()).isEqualTo("2026-12-01T10:00");
            verify(jwtService).saveRefreshTokenToRedis(userId, "ref");
            assertAuthCookiesIssued("acc", "ref");
        }

        @Test
        @DisplayName("duplicate email or username -> 409 CONFLICT, user never created")
        void register_duplicate() {
            when(authService.checkUserExists("mazen@example.com", "mazen")).thenReturn(true);

            assertThatThrownBy(() -> controller.register(request(PASSWORD, PASSWORD), response))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT));
            verify(authService, never()).createUser(any(), any(), any());
            verifyNoInteractions(jwtService);
            assertThat(setCookies()).isEmpty();
        }

        @Test
        @DisplayName("password != confirmPassword -> 400, user never created")
        void register_passwordMismatch() {
            when(authService.checkUserExists("mazen@example.com", "mazen")).thenReturn(false);

            assertThatThrownBy(() -> controller.register(request(PASSWORD, "Other!Pass1"), response))
                    .isInstanceOfSatisfying(ApiException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(ex.getMessage()).isEqualTo("Passwords have to match");
                    });
            verify(authService, never()).createUser(any(), any(), any());
            assertThat(setCookies()).isEmpty();
        }
    }

    @Nested
    @DisplayName("POST /login (Req 2)")
    class Login {

        @Test
        @DisplayName("success -> 200, user DTO, both cookies issued, refresh token persisted in Redis")
        void login_success() {
            when(authService.Login("mazen@example.com", PASSWORD)).thenReturn(user);
            stubTokenIssuing("acc", "ref");

            ResponseEntity<Map<String, Object>> res =
                    controller.login(new LoginRequest("mazen@example.com", PASSWORD), response);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody()).containsEntry("message", "Logged in successfully");
            assertThat(((SavedUser) res.getBody().get("user")).id()).isEqualTo(userId);
            var order = inOrder(jwtService);
            order.verify(jwtService).generateAccessToken(userId);
            order.verify(jwtService).generateRefreshToken(userId);
            order.verify(jwtService).saveRefreshTokenToRedis(userId, "ref");
            assertAuthCookiesIssued("acc", "ref");
        }

        @Test
        @DisplayName("bad credentials -> 401 propagated, no cookies issued")
        void login_badCredentials() {
            when(authService.Login("mazen@example.com", "wrong"))
                    .thenThrow(new ApiException("Invalid email or password", HttpStatus.UNAUTHORIZED));

            assertThatThrownBy(() -> controller.login(new LoginRequest("mazen@example.com", "wrong"), response))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
            verifyNoInteractions(jwtService);
            assertThat(setCookies()).isEmpty();
        }
    }

    @Nested
    @DisplayName("POST /refresh (Req 3)")
    class Refresh {

        @Test
        @DisplayName("missing cookie -> 401")
        void refresh_missingCookie() {
            assertThatThrownBy(() -> controller.refresh(null, response))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
            verifyNoInteractions(jwtService);
        }

        @Test
        @DisplayName("expired / bad-signature token -> 401, Redis never consulted")
        void refresh_invalidSignature() {
            when(jwtService.validateRefreshToken("bad")).thenReturn(false);

            assertThatThrownBy(() -> controller.refresh("bad", response))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
            verify(jwtService, never()).validateRefreshTokenWithRedis(any(), any());
            verify(jwtService, never()).saveRefreshTokenToRedis(any(), any());
        }

        @Test
        @DisplayName("validly signed but not the token stored in Redis (reused / revoked) -> 401, no rotation")
        void refresh_reusedToken() {
            when(jwtService.validateRefreshToken("old")).thenReturn(true);
            when(jwtService.extractUserIdFromRefresh("old")).thenReturn(userId);
            when(jwtService.validateRefreshTokenWithRedis("old", userId)).thenReturn(false);

            assertThatThrownBy(() -> controller.refresh("old", response))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
            verify(jwtService, never()).generateAccessToken(any());
            verify(jwtService, never()).saveRefreshTokenToRedis(any(), any());
            assertThat(setCookies()).isEmpty();
        }

        @Test
        @DisplayName("valid token -> 200, NEW pair issued and the stored refresh token replaced (rotation)")
        void refresh_rotatesTokens() {
            when(jwtService.validateRefreshToken("current")).thenReturn(true);
            when(jwtService.extractUserIdFromRefresh("current")).thenReturn(userId);
            when(jwtService.validateRefreshTokenWithRedis("current", userId)).thenReturn(true);
            stubTokenIssuing("acc2", "ref2");

            ResponseEntity<?> res = controller.refresh("current", response);

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody()).isEqualTo(Map.of("message", "Token successfully renewed"));
            verify(jwtService).saveRefreshTokenToRedis(userId, "ref2");
            assertAuthCookiesIssued("acc2", "ref2");
        }
    }

    @Nested
    @DisplayName("POST /logout (Req 4)")
    class Logout {

        @Test
        @DisplayName("no principal -> 401")
        void logout_unauthenticated() {
            assertThatThrownBy(() -> controller.logout(response, null))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
            verifyNoInteractions(jwtService);
        }

        @Test
        @DisplayName("authenticated -> refresh token revoked in Redis and both cookies cleared (Max-Age=0)")
        void logout_success() {
            ResponseEntity<?> res = controller.logout(response, principalOf(userId));

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            verify(jwtService).deleteRefreshTokenFromRedis(userId);
            assertThat(setCookies()).hasSize(2);
            assertThat(setCookies().get(0)).startsWith("accessToken=;").contains("Max-Age=0", "HttpOnly");
            assertThat(setCookies().get(1)).startsWith("refreshToken=;").contains("Max-Age=0", "HttpOnly");
        }
    }

    @Nested
    @DisplayName("POST /forgot-password and /reset-password (Req 5)")
    class PasswordReset {

        @ParameterizedTest(name = "email = [{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "\t"})
        @DisplayName("missing / blank email -> 400")
        void forgot_blankEmail(String email) {
            Map<String, String> body = new HashMap<>();
            body.put("email", email);

            assertThatThrownBy(() -> controller.forgotPassword(body))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verifyNoInteractions(authService);
        }

        @Test
        @DisplayName("empty JSON body -> 400")
        void forgot_noEmailKey() {
            assertThatThrownBy(() -> controller.forgotPassword(Map.of()))
                    .isInstanceOf(ApiException.class);
        }

        @Test
        @DisplayName("any email -> same generic 200 message (does not reveal whether the account exists)")
        void forgot_genericResponse() {
            ResponseEntity<Map<String, String>> res = controller.forgotPassword(Map.of("email", "x@y.com"));

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(res.getBody().get("message")).startsWith("If an account with that email exists");
            verify(authService).processForgotPassword("x@y.com");
        }

        @Test
        @DisplayName("reset -> delegates token + both passwords to the service, 200")
        void reset_success() {
            ResponseEntity<Map<String, String>> res =
                    controller.resetPassword("tok", new ResetPasswordRecord("N3w!Password", "N3w!Password"));

            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
            verify(authService).processResetPassword("tok", "N3w!Password", "N3w!Password");
        }

        @Test
        @DisplayName("reset with blank new password -> 400 (defensive check behind @Valid)")
        void reset_blankPassword() {
            assertThatThrownBy(() -> controller.resetPassword("tok", new ResetPasswordRecord(" ", " ")))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verifyNoInteractions(authService);
        }

        @Test
        @DisplayName("reset with null new password -> 400 (defensive check behind @Valid)")
        void reset_nullPassword() {
            assertThatThrownBy(() -> controller.resetPassword("tok", new ResetPasswordRecord(null, null)))
                    .isInstanceOfSatisfying(ApiException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            verifyNoInteractions(authService);
        }
    }
}
