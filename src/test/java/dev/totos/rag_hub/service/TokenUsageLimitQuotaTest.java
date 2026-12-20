package dev.totos.rag_hub.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
@DisplayName("TokenUsageLimitQuota - Monthly Quota Boundaries & Redis TTL (Req 23)")
class TokenUsageLimitQuotaTest {

    @Mock
    private ReactiveRedisTemplate<String, Long> redisTemplate;

    @Mock
    private ReactiveValueOperations<String, Long> valueOps;

    private TokenUsageLimitQuota quota;
    private UUID userId;
    private String key;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        quota = new TokenUsageLimitQuota(redisTemplate);
        userId = UUID.randomUUID();
        key = "USER:USAGE:" + userId;
    }

    @Nested
    @DisplayName("surpasedTokenUsageLimitQuota (BVA around 1,000,000)")
    class QuotaCheckTests {

        @ParameterizedTest(name = "usage = {0} -> surpassed = {1}")
        @CsvSource({
                "0,       false",
                "500000,  false",
                "999999,  false",
                "1000000, true",
                "1000001, true"
        })
        @DisplayName("BVA - quota threshold at 1,000,000 tokens")
        void quotaBoundaries(long usage, boolean expectedSurpassed) {
            when(valueOps.get(key)).thenReturn(Mono.just(usage));

            StepVerifier.create(quota.surpasedTokenUsageLimitQuota(userId))
                    .expectNext(expectedSurpassed)
                    .verifyComplete();
        }

        @Test
        @DisplayName("absent Redis key defaults to false")
        void missingKey_returnsFalse() {
            when(valueOps.get(key)).thenReturn(Mono.empty());

            StepVerifier.create(quota.surpasedTokenUsageLimitQuota(userId))
                    .expectNext(false)
                    .verifyComplete();
        }

        @Test
        @DisplayName("null userId short-circuits to false without touching Redis")
        void nullUserId_returnsFalse() {
            StepVerifier.create(quota.surpasedTokenUsageLimitQuota(null))
                    .expectNext(false)
                    .verifyComplete();

            verifyNoInteractions(valueOps);
        }
    }

    @Nested
    @DisplayName("updateTokenUsageLimitQuota & 30-day TTL")
    class QuotaUpdateTests {

        @Test
        @DisplayName("first usage sets 30-day TTL when key is newly created (newTotal == tokens)")
        void firstIncrement_sets30DayTtl() {
            when(valueOps.increment(key, 250L)).thenReturn(Mono.just(250L));
            when(redisTemplate.expire(key, Duration.ofDays(30))).thenReturn(Mono.just(true));

            StepVerifier.create(quota.updateTokenUsageLimitQuota(userId, 250L))
                    .expectNext(250L)
                    .verifyComplete();

            verify(redisTemplate).expire(key, Duration.ofDays(30));
        }

        @Test
        @DisplayName("subsequent usage increments without resetting 30-day TTL")
        void subsequentIncrement_doesNotResetTtl() {
            when(valueOps.increment(key, 300L)).thenReturn(Mono.just(1_550L));

            StepVerifier.create(quota.updateTokenUsageLimitQuota(userId, 300L))
                    .expectNext(1_550L)
                    .verifyComplete();

            verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
        }

        @Test
        @DisplayName("null userId emits IllegalArgumentException")
        void nullUserId_emitsError() {
            StepVerifier.create(quota.updateTokenUsageLimitQuota(null, 100L))
                    .expectError(IllegalArgumentException.class)
                    .verify();
        }
    }

    @Nested
    @DisplayName("deleteUserLimitToken")
    class QuotaDeleteTests {

        @Test
        @DisplayName("deletes USER:USAGE:<userId> key in Redis")
        void deletesKey() {
            when(redisTemplate.delete(key)).thenReturn(Mono.just(1L));

            StepVerifier.create(quota.deleteUserLimitToken(userId))
                    .expectNext(1L)
                    .verifyComplete();

            verify(redisTemplate).delete(key);
        }

        @Test
        @DisplayName("null userId emits IllegalArgumentException")
        void nullUserId_emitsError() {
            StepVerifier.create(quota.deleteUserLimitToken(null))
                    .expectError(IllegalArgumentException.class)
                    .verify();
        }
    }
}
