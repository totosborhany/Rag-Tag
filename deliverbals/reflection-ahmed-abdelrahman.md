# Individual Reflection — Ahmed Abdelrahman (ID: 320230152)

> **Status:** Draft grounded in verified Git history and test artifacts — **pending Ahmed's personal review & final sign-off**.

## Contributions (Verified)
- **SUT Implementation & Specification (`3d492a8`–`4e10dbd`):** Built the RAG Hub Spring Boot backend, Docker Compose stack, and SUT documentation ([CSC411_SUT_Documentation_RAG_Hub.pdf](../docs/CSC411_SUT_Documentation_RAG_Hub.pdf), [TERM_PROJECT_PROPOSAL.md](../TERM_PROJECT_PROPOSAL.md), [architecture-diagram.png](../architecture-diagram.png)).
- **Module 4 Full 4-Layer Test Suite (`2e80873`, `cbc79a3`, `2456f39`):** Implemented [ConversationServiceTest.java](../src/test/java/dev/totos/rag_hub/service/ConversationServiceTest.java) (24 unit tests), [ConversationAndChatMessageRepositoryTest.java](../src/test/java/dev/totos/rag_hub/repository/ConversationAndChatMessageRepositoryTest.java) (15 `@DataJpaTest` tests), [ConversationControllerWebMvcTest.java](../src/test/java/dev/totos/rag_hub/controllers/ConversationControllerWebMvcTest.java) (19 `@WebMvcTest` tests), [ConversationManagementIntegrationTest.java](../src/test/java/dev/totos/rag_hub/integration/ConversationManagementIntegrationTest.java) (7 E2E PostgreSQL/PgVector/Redis tests), and [SharedTestContainers.java](../src/test/java/dev/totos/rag_hub/support/SharedTestContainers.java).
- **Test Infrastructure, Defect Fixes & Deliverables:** Standardized Gradle tasks, JUnit `@Tag`s, and JaCoCo aggregation; cleaned `JwtAuthenticationFilterTest`; executed the full reproduction → fix → confirmation → regression lifecycle for D1–D6; consolidated submission deliverables in `deliverbals/`.

## Challenges Faced
- Resolving Testcontainers incompatibility with Docker Engine 29.9.2 (`testcontainers.version=1.21.4`) and `RateLimiterConfig` `@Value` Redis wiring.
- Testing `@Transactional` `TransactionSynchronization.afterCommit()` callbacks accurately across both Mockito unit tests and real Spring Boot commit/rollback integration tests.
- Seeding deterministic `created_at` timestamps for cursor pagination tests without sleeps despite unconditional `@PrePersist` hooks, and isolating host-dependent Tika OCR failures (`ENV-1`).

## Lessons Learned *(Pending Ahmed's personal additions)*
- Real containerized persistence tests catch database-specific behaviors (PostgreSQL `25P02` aborted transactions, real PgVector JSONB metadata filter deletes, Hikari/DDL shutdown ordering) that mocks cannot reveal.
- Keeping initial failing reproduction logs separate from post-fix confirmation logs makes defect verification indisputable.
- *(Add personal reflections on teamwork and course takeaways before final submission.)*
