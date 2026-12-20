package dev.totos.rag_hub.controllers;

import dev.totos.rag_hub.entity.User;
import dev.totos.rag_hub.exception.ApiException;
import dev.totos.rag_hub.records.SavedUser;
import dev.totos.rag_hub.records.UserPasswordRecord;
import dev.totos.rag_hub.records.UserUpdateRecord;
import dev.totos.rag_hub.service.UserService;
import dev.totos.rag_hub.service.authService;
import dev.totos.rag_hub.utils.CookieUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Module 2 - User Profile Management.
 * Unit tests for {@link UserController}: GET / PUT / DELETE /users/me and PUT /users/me/password (Req 6-9).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("UserController - /api/v1/users/me endpoints")
class UserControllerTest {

    @Mock UserService userService;
    @Mock authService authService;

    UserController controller;
    MockHttpServletResponse response;
    UUID userId;
    Principal principal;
    User user;

    @BeforeEach
    void setUp() {
        controller = new UserController(userService, authService, new CookieUtils());
        response = new MockHttpServletResponse();
        userId = UUID.randomUUID();
        principal = new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of());
        user = new User("mazen", "mazen@example.com", "$2a$10$hash");
        user.setId(userId);
        user.setCreatedAt(LocalDateTime.of(2026, 12, 1, 10, 0, 0));
    }

    @Test
    @DisplayName("GET /me -> 200 with id, username, email, createdAt (no password hash exposed)")
    void findMe() {
        when(userService.findMe(userId)).thenReturn(user);

        ResponseEntity<Map<String, Object>> res = controller.FindMe(principal);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        SavedUser dto = (SavedUser) res.getBody().get("user");
        assertThat(dto).isEqualTo(new SavedUser(userId, "mazen", "mazen@example.com", "2026-12-01T10:00"));
        assertThat(res.getBody().toString()).doesNotContain("$2a$10$hash");
    }

    @Test
    @DisplayName("GET /me for a deleted account -> service 404 propagated")
    void findMe_notFound() {
        when(userService.findMe(userId)).thenThrow(new ApiException("Sorry user doesnt exist", HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> controller.FindMe(principal))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    @DisplayName("PUT /me with an empty payload (both fields null) -> 400, service never called")
    void update_emptyPayload() {
        assertThatThrownBy(() -> controller.updateUser(principal, new UserUpdateRecord(null, null)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("Please include fields to update");
                });
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("PUT /me -> 200 with the updated DTO")
    void update_success() {
        user.setEmail("new@example.com");
        when(userService.updateUser(userId, "new@example.com", null)).thenReturn(user);

        ResponseEntity<Map<String, Object>> res =
                controller.updateUser(principal, new UserUpdateRecord("new@example.com", null));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("message", "User updated successfully!");
        assertThat(((SavedUser) res.getBody().get("user")).email()).isEqualTo("new@example.com");
    }

    @Test
    @DisplayName("PUT /me with a taken username -> 409 propagated")
    void update_conflict() {
        when(userService.updateUser(userId, null, "taken"))
                .thenThrow(new ApiException("Sorry, this username is already taken", HttpStatus.CONFLICT));

        assertThatThrownBy(() -> controller.updateUser(principal, new UserUpdateRecord(null, "taken")))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    @DisplayName("PUT /me/password -> delegates old/new/confirm to the service, 200")
    void changePassword() {
        ResponseEntity<Map<String, Object>> res = controller.updatePassword(principal,
                new UserPasswordRecord("Old!Pass1", "N3w!Password", "N3w!Password"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("message", "Password successfully updated");
        verify(userService).updateUserPassword(userId, "Old!Pass1", "N3w!Password", "N3w!Password");
    }

    @Test
    @DisplayName("DELETE /me -> 204, cascade delete invoked, both auth cookies cleared")
    void deleteMe() {
        ResponseEntity<?> res = controller.DeleteMe(principal, response);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(res.getBody()).isNull();
        verify(userService).deleteMe(userId);
        List<String> cookies = response.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(cookies).hasSize(2);
        assertThat(cookies.get(0)).startsWith("accessToken=;").contains("Max-Age=0");
        assertThat(cookies.get(1)).startsWith("refreshToken=;").contains("Max-Age=0");
    }

    @Test
    @DisplayName("DELETE /me failing in the service -> cookies are NOT cleared")
    void deleteMe_failure_keepsCookies() {
        org.mockito.Mockito.doThrow(new ApiException("User not found or already deleted", HttpStatus.NOT_FOUND))
                .when(userService).deleteMe(userId);

        assertThatThrownBy(() -> controller.DeleteMe(principal, response)).isInstanceOf(ApiException.class);
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }
}
