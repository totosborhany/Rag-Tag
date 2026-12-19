package dev.totos.rag_hub.service;

import dev.totos.rag_hub.utils.CookieUtils;
import dev.totos.rag_hub.utils.RedisUtil;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Unit tests for {@link JwtService} (Req. 2, 3, 4, 25).
 * Techniques: white-box statement/branch testing, state-transition testing of the
 * refresh-token lifecycle (active -> rotated -> revoked / expired).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("JwtService - token generation, validation & refresh-token lifecycle")
class JwtServiceTest {

    static final String ACCESS_SECRET = "test-access-secret-that-is-at-least-256-bits-long!!";
    static final String REFRESH_SECRET = "test-refresh-secret-that-is-at-least-256-bits-long!";
    static final long ACCESS_EXPIRATION_MS = 15 * 60 * 1000L;
    static final long REFRESH_EXPIRATION_MS = 7 * 24 * 60 * 60 * 1000L;

    @Mock
    RedisUtil redisUtil;

    JwtService jwtService;
    UUID userId;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(redisUtil, new CookieUtils());
        ReflectionTestUtils.setField(jwtService, "accessSecret", ACCESS_SECRET);
        ReflectionTestUtils.setField(jwtService, "refreshSecret", REFRESH_SECRET);
        ReflectionTestUtils.setField(jwtService, "accessExpiration", ACCESS_EXPIRATION_MS);
        ReflectionTestUtils.setField(jwtService, "refreshExpiration", REFRESH_EXPIRATION_MS);
        userId = UUID.randomUUID();
    }

    /** Signs a token exactly the way the SUT does, but with arbitrary iat / exp (used to simulate old or expired tokens). */
    static String signedToken(String secret, UUID subject, Date issuedAt, Date expiration) {
        return Jwts.builder()
                .subject(subject.toString())
                .issuedAt(issuedAt)
                .expiration(expiration)
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }

    @Nested
    @DisplayName("Access token")
    class AccessToken {

        @Test
        @DisplayName("generated token is a valid 3-part JWT whose subject is the user id")
        void generateAccessToken_roundTrip() {
            String token = jwtService.generateAccessToken(userId);

            assertThat(token.split("\\.")).hasSize(3);
            assertThat(jwtService.validateAccessToken(token)).isTrue();
            assertThat(jwtService.extractUserIdFromAccess(token)).isEqualTo(userId);
        }

        @Test
        @DisplayName("expiration claim is ~15 minutes after issue time")
        void accessToken_hasConfiguredLifetime() {
            String token = jwtService.generateAccessToken(userId);
            var claims = Jwts.parser()
                    .verifyWith(Keys.hmacShaKeyFor(ACCESS_SECRET.getBytes(StandardCharsets.UTF_8)))
                    .build().parseSignedClaims(token).getPayload();

            long lifetime = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
            assertThat(lifetime).isBetween(ACCESS_EXPIRATION_MS - 1000, ACCESS_EXPIRATION_MS + 1000);
        }

        @Test
        @DisplayName("expired access token is rejected")
        void expiredAccessToken_isInvalid() {
            ReflectionTestUtils.setField(jwtService, "accessExpiration", -1000L);
            String expired = jwtService.generateAccessToken(userId);

            assertThat(jwtService.validateAccessToken(expired)).isFalse();
        }

        @Test
        @DisplayName("tampered payload / signature is rejected")
        void tamperedAccessToken_isInvalid() {
            String token = jwtService.generateAccessToken(userId);
            String[] parts = token.split("\\.");
            String tamperedSignature = parts[0] + "." + parts[1] + "." + new StringBuilder(parts[2]).reverse();
            String otherSubject = jwtService.generateAccessToken(UUID.randomUUID()).split("\\.")[1];
            String swappedPayload = parts[0] + "." + otherSubject + "." + parts[2];

            assertThat(jwtService.validateAccessToken(tamperedSignature)).isFalse();
            assertThat(jwtService.validateAccessToken(swappedPayload)).isFalse();
        }

        @Test
        @DisplayName("malformed, empty and null strings are rejected without throwing")
        void garbageAccessToken_isInvalid() {
            assertThat(jwtService.validateAccessToken("not-a-jwt")).isFalse();
            assertThat(jwtService.validateAccessToken("")).isFalse();
            assertThat(jwtService.validateAccessToken(null)).isFalse();
        }

        @Test
        @DisplayName("a refresh token cannot be used as an access token (different secrets)")
        void refreshToken_isNotAcceptedAsAccessToken() {
            String refresh = jwtService.generateRefreshToken(userId);

            assertThat(jwtService.validateAccessToken(refresh)).isFalse();
        }

        @Test
        @DisplayName("extracting the user id from an invalid token throws a JwtException")
        void extractUserIdFromAccess_invalidToken_throws() {
            String refresh = jwtService.generateRefreshToken(userId);

            assertThatThrownBy(() -> jwtService.extractUserIdFromAccess(refresh))
                    .isInstanceOf(io.jsonwebtoken.JwtException.class);
        }
    }

    @Nested
    @DisplayName("Refresh token")
    class RefreshToken {

        @Test
        @DisplayName("generated token validates with the refresh secret and carries the user id")
        void generateRefreshToken_roundTrip() {
            String token = jwtService.generateRefreshToken(userId);

            assertThat(jwtService.validateRefreshToken(token)).isTrue();
            assertThat(jwtService.extractUserIdFromRefresh(token)).isEqualTo(userId);
        }

        @Test
        @DisplayName("an access token cannot be used as a refresh token")
        void accessToken_isNotAcceptedAsRefreshToken() {
            String access = jwtService.generateAccessToken(userId);

            assertThat(jwtService.validateRefreshToken(access)).isFalse();
        }

        @Test
        @DisplayName("expiration claim is ~7 days after issue time")
        void refreshToken_hasConfiguredLifetime() {
            String token = jwtService.generateRefreshToken(userId);
            var claims = Jwts.parser()
                    .verifyWith(Keys.hmacShaKeyFor(REFRESH_SECRET.getBytes(StandardCharsets.UTF_8)))
                    .build().parseSignedClaims(token).getPayload();

            long lifetime = claims.getExpiration().getTime() - claims.getIssuedAt().getTime();
            assertThat(lifetime).isBetween(REFRESH_EXPIRATION_MS - 1000, REFRESH_EXPIRATION_MS + 1000);
        }

        @Test
        @DisplayName("save / delete delegate to RedisUtil with the right key type")
        void redisDelegation() {
            jwtService.saveRefreshTokenToRedis(userId, "tok");
            jwtService.deleteRefreshTokenFromRedis(userId);

            verify(redisUtil).saveRefreshTokenToRedis(userId, "tok");
            verify(redisUtil).deleteFromRedis(eq("refreshToken"), eq(userId), isNull());
        }

        @Test
        @DisplayName("validateRefreshTokenWithRedis: true only when the token equals the stored one")
        void validateWithRedis_matchAndMismatch() {
            when(redisUtil.getRefreshTokenFromredis(userId)).thenReturn("stored-token");

            assertThat(jwtService.validateRefreshTokenWithRedis("stored-token", userId)).isTrue();
            assertThat(jwtService.validateRefreshTokenWithRedis("other-token", userId)).isFalse();
        }

        @Test
        @DisplayName("validateRefreshTokenWithRedis: false when nothing is stored (revoked / TTL expired)")
        void validateWithRedis_nothingStored() {
            when(redisUtil.getRefreshTokenFromredis(userId)).thenReturn(null);

            assertThat(jwtService.validateRefreshTokenWithRedis("any", userId)).isFalse();
        }

        @Test
        @DisplayName("validateRefreshTokenWithRedis: null token or null user id short-circuit to false")
        void validateWithRedis_nullArguments() {
            assertThat(jwtService.validateRefreshTokenWithRedis(null, userId)).isFalse();
            assertThat(jwtService.validateRefreshTokenWithRedis("tok", null)).isFalse();
            verify(redisUtil, never()).getRefreshTokenFromredis(any());
        }
    }

    /**
     * State-transition testing of the refresh-token lifecycle using an in-memory stand-in for Redis.
     * States: NONE -> ACTIVE -> ROTATED (old token dead, new token active) -> REVOKED ; ACTIVE -> EXPIRED.
     */
    @Nested
    @DisplayName("State transitions: active -> rotated -> revoked / expired")
    class RefreshTokenLifecycle {

        final Map<String, String> fakeRedis = new HashMap<>();

        @BeforeEach
        void wireFakeRedis() {
            lenient().doAnswer(inv -> fakeRedis.put("refreshToken:" + inv.getArgument(0), inv.getArgument(1)))
                    .when(redisUtil).saveRefreshTokenToRedis(any(UUID.class), anyString());
            lenient().when(redisUtil.getRefreshTokenFromredis(any(UUID.class)))
                    .thenAnswer(inv -> fakeRedis.get("refreshToken:" + inv.getArgument(0)));
            lenient().doAnswer(inv -> fakeRedis.remove("refreshToken:" + inv.getArgument(1)))
                    .when(redisUtil).deleteFromRedis(eq("refreshToken"), any(UUID.class), isNull());
        }

        /** Mirrors the decision made by AuthController#refresh. */
        boolean refreshAccepted(String token) {
            return token != null
                    && jwtService.validateRefreshToken(token)
                    && jwtService.validateRefreshTokenWithRedis(token, jwtService.extractUserIdFromRefresh(token));
        }

        @Test
        @DisplayName("NONE -> ACTIVE: a freshly issued & stored token is accepted")
        void issuedToken_isActive() {
            String token = jwtService.generateRefreshToken(userId);
            jwtService.saveRefreshTokenToRedis(userId, token);

            assertThat(refreshAccepted(token)).isTrue();
        }

        @Test
        @DisplayName("ACTIVE -> ROTATED: the new token is accepted and the old one is rejected (reuse detection)")
        void rotation_rejectsOldToken() {
            Date oneMinuteAgo = new Date(System.currentTimeMillis() - 60_000);
            String oldToken = signedToken(REFRESH_SECRET, userId, oneMinuteAgo,
                    new Date(oneMinuteAgo.getTime() + REFRESH_EXPIRATION_MS));
            jwtService.saveRefreshTokenToRedis(userId, oldToken);
            assertThat(refreshAccepted(oldToken)).isTrue();

            // rotation (what AuthController#refresh does on success)
            String newToken = jwtService.generateRefreshToken(userId);
            jwtService.saveRefreshTokenToRedis(userId, newToken);

            assertThat(newToken).isNotEqualTo(oldToken);
            assertThat(refreshAccepted(newToken)).isTrue();
            assertThat(refreshAccepted(oldToken)).as("old token must be rejected after rotation").isFalse();
        }

        @Test
        @DisplayName("ACTIVE -> REVOKED: after logout the token is rejected although its signature is still valid")
        void logout_revokesToken() {
            String token = jwtService.generateRefreshToken(userId);
            jwtService.saveRefreshTokenToRedis(userId, token);

            jwtService.deleteRefreshTokenFromRedis(userId);

            assertThat(jwtService.validateRefreshToken(token)).isTrue();
            assertThat(refreshAccepted(token)).isFalse();
        }

        @Test
        @DisplayName("ACTIVE -> EXPIRED: a token past its exp claim is rejected even if still stored in Redis")
        void expiredToken_isRejected() {
            Date eightDaysAgo = new Date(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000);
            String expired = signedToken(REFRESH_SECRET, userId, eightDaysAgo,
                    new Date(eightDaysAgo.getTime() + REFRESH_EXPIRATION_MS));
            fakeRedis.put("refreshToken:" + userId, expired);

            assertThat(refreshAccepted(expired)).isFalse();
        }

        @Test
        @DisplayName("a forged token for another user (signed with a foreign key) is rejected")
        void forgedToken_isRejected() {
            String foreignSecret = "an-attacker-controlled-secret-also-256-bits-long!!";
            String forged = signedToken(foreignSecret, userId, new Date(),
                    new Date(System.currentTimeMillis() + REFRESH_EXPIRATION_MS));
            jwtService.saveRefreshTokenToRedis(userId, jwtService.generateRefreshToken(userId));

            assertThat(refreshAccepted(forged)).isFalse();
        }

        @Test
        @Tag("known-defect")
        @DisplayName("DEFECT: two refresh tokens issued for the same user in the same second must differ")
        void rotationWithinSameSecond_mustProduceNewToken() {
            // Req 3: "rotates the token pair". The SUT builds tokens only from (sub, iat, exp) with
            // second-precision timestamps and no unique 'jti', so a rotation inside the same second
            // re-issues the IDENTICAL token and the "old" token is still accepted.
            String first = jwtService.generateRefreshToken(userId);
            jwtService.saveRefreshTokenToRedis(userId, first);
            String rotated = jwtService.generateRefreshToken(userId);
            jwtService.saveRefreshTokenToRedis(userId, rotated);

            assertThat(rotated).as("rotated refresh token").isNotEqualTo(first);
            assertThat(refreshAccepted(first)).as("pre-rotation token must be dead").isFalse();
        }
    }

    @Test
    @DisplayName("a secret shorter than 256 bits is refused by the HMAC key builder")
    void weakSecret_isRefused() {
        ReflectionTestUtils.setField(jwtService, "accessSecret", "short");

        assertThatThrownBy(() -> jwtService.generateAccessToken(userId))
                .isInstanceOf(io.jsonwebtoken.security.WeakKeyException.class);
    }
}
