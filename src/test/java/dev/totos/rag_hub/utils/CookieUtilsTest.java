package dev.totos.rag_hub.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.ResponseCookie;

import java.time.Duration;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Unit tests for {@link CookieUtils}: dual-cookie security flags (Req 2, 3, 4).
 */
@Tag("unit")
@DisplayName("CookieUtils - HttpOnly / Secure / SameSite=Strict auth cookies")
class CookieUtilsTest {

    private final CookieUtils cookieUtils = new CookieUtils();

    static Stream<ResponseCookie> allCookies() {
        CookieUtils c = new CookieUtils();
        return Stream.of(c.createAccessCookie("a"), c.createRefreshCookie("r"),
                c.clearAccessCookie(), c.clearRefreshCookie());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("allCookies")
    @DisplayName("every auth cookie is HttpOnly, Secure and SameSite=Strict")
    void allCookies_haveSecurityFlags(ResponseCookie cookie) {
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.isSecure()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
        assertThat(cookie.toString()).contains("HttpOnly", "Secure", "SameSite=Strict");
    }

    @Test
    @DisplayName("access cookie: name, value, /api/v1/ path, 15-minute max-age")
    void accessCookie() {
        ResponseCookie cookie = cookieUtils.createAccessCookie("jwt-access");

        assertThat(cookie.getName()).isEqualTo("accessToken");
        assertThat(cookie.getValue()).isEqualTo("jwt-access");
        assertThat(cookie.getPath()).isEqualTo("/api/v1/");
        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    @DisplayName("refresh cookie: name, value, scoped to /api/v1/auth/refresh, 7-day max-age")
    void refreshCookie() {
        ResponseCookie cookie = cookieUtils.createRefreshCookie("jwt-refresh");

        assertThat(cookie.getName()).isEqualTo("refreshToken");
        assertThat(cookie.getValue()).isEqualTo("jwt-refresh");
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth/refresh");
        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofDays(7));
    }

    @Test
    @DisplayName("clear cookies: same names, empty value, Max-Age=0")
    void clearCookies() {
        ResponseCookie access = cookieUtils.clearAccessCookie();
        ResponseCookie refresh = cookieUtils.clearRefreshCookie();

        assertThat(access.getName()).isEqualTo("accessToken");
        assertThat(refresh.getName()).isEqualTo("refreshToken");
        assertThat(access.getValue()).isEmpty();
        assertThat(refresh.getValue()).isEmpty();
        assertThat(access.getMaxAge()).isZero();
        assertThat(refresh.getMaxAge()).isZero();
        assertThat(access.toString()).contains("Max-Age=0");
    }

    @Test
    @Tag("known-defect")
    @DisplayName("DEFECT: clear cookies must use the same Path as the cookies they delete")
    void clearCookies_mustMatchOriginalPath() {
        // Req 4 "clearing authentication cookies": a browser only deletes a cookie when name+domain+PATH
        // match. The SUT sets accessToken on /api/v1/ and refreshToken on /api/v1/auth/refresh, but clears
        // them on "/", so after logout / account deletion the original cookies stay in the browser.
        assertThat(cookieUtils.clearAccessCookie().getPath())
                .isEqualTo(cookieUtils.createAccessCookie("x").getPath());
        assertThat(cookieUtils.clearRefreshCookie().getPath())
                .isEqualTo(cookieUtils.createRefreshCookie("x").getPath());
    }
}
