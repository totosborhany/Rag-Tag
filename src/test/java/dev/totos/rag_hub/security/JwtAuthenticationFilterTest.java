
package dev.totos.rag_hub.security;

import dev.totos.rag_hub.exception.GlobalExceptionHandler;
import dev.totos.rag_hub.records.ErrorResponse;
import dev.totos.rag_hub.service.JwtService;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("JwtAuthenticationFilter - cookie-based authentication")
class JwtAuthenticationFilterTest {

    @Mock JwtService jwtService;
    @Mock HandlerExceptionResolver resolver;
    @Mock FilterChain filterChain;

    JwtAuthenticationFilter filter;
    MockHttpServletRequest request;
    MockHttpServletResponse response;
    MockFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(jwtService, resolver);
        request = new MockHttpServletRequest("GET", "/api/v1/users/me");
        response = new MockHttpServletResponse();
        chain = new MockFilterChain();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // Remote authentication tests

    @Test
    @DisplayName("valid accessToken cookie -> SecurityContext populated with principal = userId")
    void validToken_authenticates() throws Exception {
        UUID userId = UUID.randomUUID();
        request.setCookies(new Cookie("accessToken", "good"));
        when(jwtService.validateAccessToken("good")).thenReturn(true);
        when(jwtService.extractUserIdFromAccess("good")).thenReturn(userId);

        filter.doFilter(request, response, chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.isAuthenticated()).isTrue();
        assertThat(auth.getName()).isEqualTo(userId.toString());
        assertThat(auth.getCredentials()).isNull();
        assertThat(chain.getRequest()).isSameAs(request);
    }

    @Test
    @DisplayName("no cookies -> anonymous, chain continues")
    void noCookies_anonymous() throws Exception {
        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(chain.getRequest()).isSameAs(request);
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("only unrelated cookies -> token ignored")
    void unrelatedCookies_ignored() throws Exception {
        request.setCookies(new Cookie("refreshToken", "r"), new Cookie("XSRF-TOKEN", "x"));

        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(jwtService);
    }

    @Test
    @DisplayName("invalid / expired token -> anonymous, user id never extracted")
    void invalidToken_anonymous() throws Exception {
        request.setCookies(new Cookie("accessToken", "expired"));
        when(jwtService.validateAccessToken("expired")).thenReturn(false);

        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtService, never()).extractUserIdFromAccess(anyString());
        assertThat(chain.getRequest()).isSameAs(request);
    }

    @Test
    @DisplayName("JwtException while parsing -> delegated to resolver as BadCredentialsException")
    void jwtException_resolvedAsBadCredentials() throws Exception {
        request.setCookies(new Cookie("accessToken", "weird"));
        when(jwtService.validateAccessToken("weird")).thenReturn(true);
        when(jwtService.extractUserIdFromAccess("weird"))
                .thenThrow(new MalformedJwtException("bad"));

        filter.doFilter(request, response, chain);

        ArgumentCaptor<Exception> ex = ArgumentCaptor.forClass(Exception.class);
        verify(resolver).resolveException(eq(request), eq(response), isNull(), ex.capture());
        assertThat(ex.getValue()).isInstanceOf(BadCredentialsException.class)
                .hasMessageContaining("Invalid or expired JWT token");
        assertThat(chain.getRequest()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("entry point delegates authentication failures to MVC exception resolver")
    void entryPoint_delegatesToResolver() {
        var entryPoint = new DelegatingAuthenticationEntryPoint(resolver);
        var failure = new InsufficientAuthenticationException("Full authentication is required");

        entryPoint.commence(request, response, failure);

        verify(resolver).resolveException(request, response, null, failure);
    }

    @Test
    @DisplayName("AuthenticationException becomes structured 401 JSON ErrorResponse")
    void authenticationException_mapsTo401() {
        ResponseEntity<ErrorResponse> res = new GlobalExceptionHandler()
                .handleAuthenticationException(new BadCredentialsException("x"), request);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().status()).isEqualTo(401);
        assertThat(res.getBody().path()).isEqualTo("/api/v1/users/me");
        assertThat(res.getBody().error()).contains("Invalid or expired credentials");
        assertThat(res.getBody().timestamp()).isNotNull();
        verify(resolver, never()).resolveException(any(), any(), any(), any());
    }

    // Local conversation-management test commit additions

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/auth/register",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/api/v1/auth/forgot-password",
            "/api/v1/auth/reset-password",
            "/actuator/health",
            "/actuator/info",
            "/v3/api-docs/swagger-config",
            "/swagger-ui/index.html",
            "/swagger-ui.html"
    })
    void shouldSkipPublicEndpointsEvenWhenExpiredAccessTokenCookieIsPresent(String path)
            throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setServletPath(path);
        req.setCookies(new Cookie("accessToken", "expired-jwt-token"));
        MockHttpServletResponse res = new MockHttpServletResponse();

//        when(jwtService.validateAccessToken("expired-jwt-token"))
//                .thenThrow(new ExpiredJwtException(null, null, "JWT expired"));

        filter.doFilter(req, res, filterChain);

        verify(filterChain).doFilter(req, res);
        verifyNoInteractions(jwtService, resolver);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/auth/logout",
            "/api/v1/users/me",
            "/api/v1/conversations",
            "/api/v1/documents"
    })
    void shouldFilterProtectedEndpointsAndResolveJwtExceptionAsBadCredentials(String path)
            throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setServletPath(path);
        req.setCookies(new Cookie("accessToken", "expired-jwt-token"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        when(jwtService.validateAccessToken("expired-jwt-token"))
                .thenThrow(new ExpiredJwtException(null, null, "JWT expired"));

        filter.doFilter(req, res, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        verify(resolver).resolveException(
                eq(req), eq(res), isNull(), any(BadCredentialsException.class));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void shouldAuthenticateProtectedEndpointWithValidAccessTokenCookie() throws Exception {
        UUID userId = UUID.randomUUID();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/users/me");
        req.setServletPath("/api/v1/users/me");
        req.setCookies(new Cookie("accessToken", "valid-jwt-token"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        when(jwtService.validateAccessToken("valid-jwt-token")).thenReturn(true);
        when(jwtService.extractUserIdFromAccess("valid-jwt-token")).thenReturn(userId);

        filter.doFilter(req, res, filterChain);

        verify(filterChain).doFilter(req, res);
        verifyNoInteractions(resolver);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName())
                .isEqualTo(userId.toString());
    }
}
