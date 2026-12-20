package dev.totos.rag_hub.service;

import dev.totos.rag_hub.support.AbstractIntegrationTest;
import dev.totos.rag_hub.utils.RedisUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class RedisAndQuotaIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private RedisUtil redisUtil;

    @Autowired
    private TokenUsageLimitQuota tokenUsageLimitQuota;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @LocalServerPort
    private int port;

    @Test
    void redisUtil_storesRefreshAndResetTokensWithExpectedTtlsAndDeletion() {
        UUID userId = UUID.randomUUID();
        String refreshToken = "refresh-" + userId;
        String resetToken = "reset-" + UUID.randomUUID();

        redisUtil.saveRefreshTokenToRedis(userId, refreshToken);
        assertThat(redisUtil.getRefreshTokenFromredis(userId)).isEqualTo(refreshToken);
        Long refreshTtlSeconds = redisTemplate.getExpire("refreshToken:" + userId, TimeUnit.SECONDS);
        assertThat(refreshTtlSeconds).isNotNull().isGreaterThan(6L * 24 * 3600);

        redisUtil.deleteFromRedis("refreshToken", userId, null);
        assertThat(redisUtil.getRefreshTokenFromredis(userId)).isNull();

        redisUtil.saveResetTokenToredis(userId, resetToken);
        assertThat(redisUtil.getResetTokenFromredis(resetToken)).isEqualTo(userId.toString());
        Long resetTtlSeconds = redisTemplate.getExpire("resetToken:" + resetToken, TimeUnit.SECONDS);
        assertThat(resetTtlSeconds).isNotNull().isBetween(60L, 15L * 60 + 5);

        redisUtil.deleteFromRedis("resetToken", null, resetToken);
        assertThat(redisUtil.getResetTokenFromredis(resetToken)).isNull();
    }

    @Test
    void tokenUsageLimitQuota_incrementsAtomicallyEnforcesOneMillionBoundaryAndDeletes() {
        UUID userId = UUID.randomUUID();
        String usageKey = "USER:USAGE:" + userId;

        StepVerifier.create(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId))
                .expectNext(false)
                .verifyComplete();

        StepVerifier.create(tokenUsageLimitQuota.updateTokenUsageLimitQuota(userId, 999_999L))
                .expectNext(999_999L)
                .verifyComplete();

        Long ttlDays = redisTemplate.getExpire(usageKey, TimeUnit.DAYS);
        assertThat(ttlDays).isNotNull().isGreaterThanOrEqualTo(29L);

        StepVerifier.create(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId))
                .expectNext(false)
                .verifyComplete();

        StepVerifier.create(tokenUsageLimitQuota.updateTokenUsageLimitQuota(userId, 1L))
                .expectNext(1_000_000L)
                .verifyComplete();

        StepVerifier.create(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId))
                .expectNext(true)
                .verifyComplete();

        StepVerifier.create(tokenUsageLimitQuota.deleteUserLimitToken(userId))
                .expectNext(1L)
                .verifyComplete();

        StepVerifier.create(tokenUsageLimitQuota.surpasedTokenUsageLimitQuota(userId))
                .expectNext(false)
                .verifyComplete();
    }

    @Test
    void ipRateLimitingFilter_persistsBucketStateInRedisAndReturns429OnEleventhCall() {
        String pinnedIp = "127.200.0." + (Math.abs(UUID.randomUUID().hashCode()) % 200 + 10);
        HttpClient httpClient = HttpClient.create()
                .bindAddress(() -> new InetSocketAddress(pinnedIp, 0));
        WebClient client = WebClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();

        for (int i = 1; i <= 10; i++) {
            ResponseEntity<Void> resp = client.get()
                    .uri("/actuator/info")
                    .exchangeToMono(r -> r.toBodilessEntity())
                    .block();
            assertThat(resp).isNotNull();
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(resp.getHeaders().getFirst("X-Rate-Limit-Remaining")).isEqualTo(String.valueOf(10 - i));
        }

        assertThat(redisTemplate.hasKey("rate_limit:ip:" + pinnedIp)).isTrue();

        ResponseEntity<Void> blocked = client.get()
                .uri("/actuator/info")
                .exchangeToMono(r -> r.toBodilessEntity())
                .block();
        assertThat(blocked).isNotNull();
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(blocked.getHeaders().getFirst("X-Rate-Limit-Retry-After-Seconds")).isNotBlank();
    }
}
