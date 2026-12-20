# Individual Reflection — Ahmed Abdelrahman (ID: 320230152)

## Contributions (Verified)
- **SUT Implementation & Documentation (`3d492a8`–`4e10dbd`):** Built the RAG Hub Spring Boot backend, Docker Compose stack, and formal SUT documentation ([CSC411_SUT_Documentation_RAG_Hub.pdf](../docs/CSC411_SUT_Documentation_RAG_Hub.pdf), [TERM_PROJECT_PROPOSAL.md](../TERM_PROJECT_PROPOSAL.md), [architecture-diagram.png](../architecture-diagram.png)).
- **Module 4 — Conversation & Message Management (Req 15–18, 65 tests across all 4 layers):**
  - Unit: [ConversationServiceTest.java](../src/test/java/dev/totos/rag_hub/service/ConversationServiceTest.java) (24 tests)
  - Repository (`@DataJpaTest` + PostgreSQL 16): [ConversationAndChatMessageRepositoryTest.java](../src/test/java/dev/totos/rag_hub/repository/ConversationAndChatMessageRepositoryTest.java) (15 tests)
  - WebMvc Slice (`@WebMvcTest` + Spring Security): [ConversationControllerWebMvcTest.java](../src/test/java/dev/totos/rag_hub/controllers/ConversationControllerWebMvcTest.java) (19 tests)
  - End-to-End Integration (`@SpringBootTest` + PostgreSQL/PgVector/Redis): [ConversationManagementIntegrationTest.java](../src/test/java/dev/totos/rag_hub/integration/ConversationManagementIntegrationTest.java) (7 tests) + [SharedTestContainers.java](../src/test/java/dev/totos/rag_hub/support/SharedTestContainers.java) & [RagHubApplicationTests.java](../src/test/java/dev/totos/rag_hub/RagHubApplicationTests.java) (1 smoke test).
- **Module 5 — RAG Chat, Semantic Cache & Quota (Req 19–23, 36 tests):**
  - [ChatServiceTest.java](../src/test/java/dev/totos/rag_hub/service/ChatServiceTest.java) (10 tests — Reactor `StepVerifier` + Mockito + embedded HTTP SSE server covering semantic cache hit `>=0.93` vs miss, empty context `404`, SSE event ordering `sources` → `delta` → completion and upstream `502` error events, Redis 10-item history trimming, manual cache clear, and `429` fallback; **`98.2%` line coverage**).
  - [TokenUsageLimitQuotaTest.java](../src/test/java/dev/totos/rag_hub/service/TokenUsageLimitQuotaTest.java) (12 tests — `StepVerifier` BVA around `999,999` vs `1,000,000` monthly quota & 30-day TTL; **`100%` line & branch coverage**).
  - [SaveToCacheUtilTest.java](../src/test/java/dev/totos/rag_hub/utils/SaveToCacheUtilTest.java) (3 tests — metadata tagging & resilience; **`100%` line coverage**).
  - [ChatRequestValidationTest.java](../src/test/java/dev/totos/rag_hub/records/ChatRequestValidationTest.java) (11 tests — EP/BVA for prompt length `0, 1, 500, 501`; **`100%` line coverage**).
- **Module 6 — Rate Limiting & Error Handling (Req 24–25, 17 tests):**
  - [IpRateLimitingFilterTest.java](../src/test/java/dev/totos/rag_hub/security/IpRateLimitingFilterTest.java) (4 tests — Bucket4j allowed/rejected probes, `X-Rate-Limit-Remaining`, `RateLimitHandler` `429`; **`100%` line & branch coverage**).
  - [GlobalExceptionHandlerTest.java](../src/test/java/dev/totos/rag_hub/exception/GlobalExceptionHandlerTest.java) (9 tests — malformed JSON `400`, validation field maps, `CompletionException` unwrapping, `MaxUploadSizeExceededException` `413`, `RequestNotPermitted` `429`, `401`/`404`/`500`; **`100%` line & branch coverage**).
  - [RateLimitingAndErrorHandlingIntegrationTest.java](../src/test/java/dev/totos/rag_hub/integration/RateLimitingAndErrorHandlingIntegrationTest.java) (4 tests — real Redis Bucket4j `10/min` per-IP enforcement & isolation, real Resilience4j `ragLlmLimiter` `5/60s` `429` fallback, real PgVector `/cache` clear, and end-to-end `GlobalExceptionHandler`).
- **Test Infrastructure, Defect Fixes & Deliverables:** Standardized Gradle tasks, JUnit `@Tag`s, and JaCoCo aggregation (`93.66%` overall line coverage, `376/376` passing); resolved D1–D6 with preserved pre-fix reproduction, confirmation, and regression evidence; organized `deliverbals/`.

## Challenges Faced
- **Reactive & SSE Testing:** Testing `ChatService` required understanding Project Reactor assembly vs subscription semantics (e.g., `.switchIfEmpty(...)` evaluating the fallback `Mono` factory eagerly while only subscribing lazily on cache miss) and spinning up an embedded HTTP server so `WebClient` parsed genuine SSE chunks and upstream `5xx` statuses end-to-end.
- **Containerized Persistence & Rate Limiting:** Resolved Docker Engine 29.9.2 API version mismatch (`testcontainers.version=1.21.4`), PostgreSQL `25P02` aborted-transaction handling in `@DataJpaTest`, `RateLimiterConfig` `@Value` Redis binding, deterministic cursor timestamps without sleeps, and host-dependent Tika `TesseractOCRParser` failures (`ENV-1`).
- **Transaction Synchronization:** Verified `@Transactional` `TransactionSynchronization.afterCommit()` hooks accurately across both Mockito unit tests and real Spring Boot commit/rollback integration tests.

## Lessons Learned
- Combining unit tests (`StepVerifier`, Mockito, EP/BVA), WebMvc security slices, `@DataJpaTest`, and real Testcontainers (PostgreSQL + PgVector + Redis) catches real-world defects (cookie path mismatches, missing JWT `jti`, orphan PgVector vectors, `TokenTextSplitter` zero-default `maxNumChunks`, and Redis/PostgreSQL transaction edge cases) that mocks alone cannot uncover.
- Standardizing JUnit tags, Gradle tasks, and JaCoCo aggregation early prevents silent coverage gaps across modules and makes full regression verification reproducible in a single command (`./gradlew clean test jacocoTestReport`).
