package dev.totos.rag_hub.utils;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Module 1 - Authentication &amp; JWT Security.
 * Unit tests for {@link RedisUtil}: key naming and TTLs of session / reset tokens (Req 2, 3, 4, 5).
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisUtil - refresh & reset token keys and TTLs")
class RedisUtilTest {

    @Mock RedisTemplate<String, String> redisTemplate;
    @Mock ValueOperations<String, String> valueOps;

    RedisUtil redisUtil;
    UUID userId;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        redisUtil = new RedisUtil(redisTemplate);
        userId = UUID.randomUUID();
    }

    @Test
    @DisplayName("refresh token stored under refreshToken:<userId> with a 7-day TTL")
    void saveRefreshToken() {
        redisUtil.saveRefreshTokenToRedis(userId, "refresh-jwt");

        verify(valueOps).set("refreshToken:" + userId, "refresh-jwt", Duration.ofDays(7));
    }

    @Test
    @DisplayName("refresh token read back from refreshToken:<userId>")
    void getRefreshToken() {
        when(valueOps.get("refreshToken:" + userId)).thenReturn("refresh-jwt");

        assertThat(redisUtil.getRefreshTokenFromredis(userId)).isEqualTo("refresh-jwt");
    }

    @Test
    @DisplayName("reset token stored under resetToken:<token> -> userId with a 15-minute TTL")
    void saveResetToken() {
        redisUtil.saveResetTokenToredis(userId, "reset-uuid");

        verify(valueOps).set("resetToken:reset-uuid", userId.toString(), Duration.ofMinutes(15));
    }

    @Test
    @DisplayName("reset token lookup returns the owning user id (or null when absent / expired)")
    void getResetToken() {
        when(valueOps.get("resetToken:reset-uuid")).thenReturn(userId.toString());
        when(valueOps.get("resetToken:missing")).thenReturn(null);

        assertThat(redisUtil.getResetTokenFromredis("reset-uuid")).isEqualTo(userId.toString());
        assertThat(redisUtil.getResetTokenFromredis("missing")).isNull();
    }

    @ParameterizedTest(name = "type = \"{0}\"")
    @ValueSource(strings = {"refreshToken", "REFRESHTOKEN", "refreshtoken"})
    @DisplayName("deleteFromRedis(refreshToken) removes refreshToken:<userId> (case-insensitive type)")
    void deleteRefreshToken(String type) {
        redisUtil.deleteFromRedis(type, userId, null);

        verify(redisTemplate).delete("refreshToken:" + userId);
    }

    @ParameterizedTest(name = "type = \"{0}\"")
    @ValueSource(strings = {"resetToken", "RESETTOKEN"})
    @DisplayName("deleteFromRedis(resetToken) removes resetToken:<token>")
    void deleteResetToken(String type) {
        redisUtil.deleteFromRedis(type, null, "reset-uuid");

        verify(redisTemplate).delete("resetToken:reset-uuid");
    }

    @Test
    @DisplayName("deleteFromRedis with an unknown type deletes nothing")
    void deleteUnknownType() {
        redisUtil.deleteFromRedis("somethingElse", userId, "tok");

        verify(redisTemplate, never()).delete(anyString());
    }
}
