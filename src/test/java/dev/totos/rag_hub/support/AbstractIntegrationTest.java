package dev.totos.rag_hub.support;

import okhttp3.mockwebserver.MockWebServer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.main.allow-bean-definition-overriding=true",
                "spring.docker.compose.enabled=false",
                "management.health.mail.enabled=false"
        }
)
@ActiveProfiles("test")
@Import(DeterministicEmbeddingTestConfig.class)
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres")
    )
            .withDatabaseName("raghub_test")
            .withUsername("testuser")
            .withPassword("testpass");

    static final GenericContainer<?> REDIS = new GenericContainer<>(
            DockerImageName.parse("redis:7-alpine")
    ).withExposedPorts(6379);

    protected static final MockWebServer MOCK_LLM_SERVER = new MockWebServer();

    static {
        POSTGRES.start();
        REDIS.start();
        try {
            MOCK_LLM_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to start MockWebServer for LLM tests", e);
        }
    }

    @MockBean
    protected JavaMailSender javaMailSender;

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        String rawUrl = MOCK_LLM_SERVER.url("/").toString();
        String mockBaseUrl = rawUrl.endsWith("/") ? rawUrl.substring(0, rawUrl.length() - 1) : rawUrl;

        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));

        registry.add("spring.ai.openai.base-url", () -> mockBaseUrl);
        registry.add("spring.ai.openai.api-key", () -> "integration-test-gemini-key");
        registry.add("spring.ai.openai.chat.options.model", () -> "gemini-test-flash");

        registry.add("jwt.access-secret", () -> "IntegrationTestAccessSecretKeyMinimum256BitsLengthForHS256!");
        registry.add("jwt.refresh-secret", () -> "IntegrationTestRefreshSecretKeyMinimum256BitsLengthForHS256!");
        registry.add("jwt.access-expiration", () -> "900000");
        registry.add("jwt.refresh-expiration", () -> "604800000");
    }
}
