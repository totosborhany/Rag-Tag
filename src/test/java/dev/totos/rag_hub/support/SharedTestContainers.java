package dev.totos.rag_hub.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared Testcontainers instances ensuring consistent PostgreSQL (pgvector) and Redis
 * test infrastructure across @DataJpaTest and @SpringBootTest suites without hardcoding
 * Hibernate dialects or relying on host-local database services.
 */
public final class SharedTestContainers {

    private static volatile PostgreSQLContainer<?> postgres;
    private static volatile GenericContainer<?> redis;

    private SharedTestContainers() {
    }

    public static PostgreSQLContainer<?> getPostgres() {
        if (postgres == null) {
            synchronized (SharedTestContainers.class) {
                if (postgres == null) {
                    PostgreSQLContainer<?> container = new PostgreSQLContainer<>(
                            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres")
                    );
                    container.start();
                    postgres = container;
                }
            }
        }
        return postgres;
    }

    public static GenericContainer<?> getRedis() {
        if (redis == null) {
            synchronized (SharedTestContainers.class) {
                if (redis == null) {
                    GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                            .withExposedPorts(6379);
                    container.start();
                    redis = container;
                }
            }
        }
        return redis;
    }

    public static void registerPostgresProperties(DynamicPropertyRegistry registry) {
        PostgreSQLContainer<?> pg = getPostgres();
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
    }

    public static void registerRedisProperties(DynamicPropertyRegistry registry) {
        GenericContainer<?> redisContainer = getRedis();
        registry.add("spring.data.redis.host", redisContainer::getHost);
        registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
    }
}
