package dev.totos.rag_hub;

import dev.totos.rag_hub.support.SharedTestContainers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
class RagHubApplicationTests {

	@DynamicPropertySource
	static void registerContainerProperties(DynamicPropertyRegistry registry) {
		SharedTestContainers.registerPostgresProperties(registry);
		SharedTestContainers.registerRedisProperties(registry);
	}

	@Test
	void contextLoads() {
	}

}
