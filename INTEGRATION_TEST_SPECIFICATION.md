# RAG Hub — Integration Test Specification

**System Under Test (SUT):** RAG Hub Spring Boot 3.3.5 Application (Repositories, Services, Filters, Cache & Vector Store)  
**Branch:** `test/integration`  
**Framework:** JUnit 5 + Spring Boot Test + Testcontainers + Reactor `StepVerifier` + OkHttp `MockWebServer` + Mockito  
**Execution Result:** **13 / 13 Passed** (`0` Failed, `0` Errors, `0` Skipped)

---

## 1. Integration Test Architecture & Dependency Strategy

| Dependency / Boundary | Real vs. Mocked | Implementation | Purpose |
| :--- | :--- | :--- | :--- |
| **PostgreSQL + PgVector** | **Real (Containerized)** | `pgvector/pgvector:pg16` via Testcontainers `@ServiceConnection` | Verifies real SQL/JPQL queries, unique constraints, cascades, and 768-dim cosine similarity searches. |
| **Redis** | **Real (Containerized)** | `redis:7-alpine` via Testcontainers + `@DynamicPropertySource` | Verifies key TTLs, reactive atomic `INCR`, list trimming, and Bucket4j distributed rate-limit buckets. |
| **Gemini Chat LLM API** | **Mocked (Local HTTP)** | `MockWebServer` overriding `spring.ai.openai.base-url` | Exercises `ChatService` + `AiWbClient` `WebClient` SSE chunk parsing & token usage extraction offline. |
| **Gemini Embedding API** | **Mocked (Deterministic Bean)** | `DeterministicEmbeddingTestConfig` (`BeanPostProcessor`) | Converts text into deterministic 768-dim unit vectors so `PgVectorStore` runs real DB vector operations offline. |
| **SMTP Mail Server** | **Mocked (Spring Bean)** | `@MockBean JavaMailSender` | Captures outgoing password-reset emails to verify recipients and extract reset tokens without Gmail credentials. |

```mermaid
flowchart TB
    TESTS["JUnit 5 Integration Tests"] --> APP["Spring Boot Application Context"]
    APP --> PG[("PostgreSQL + PgVector<br/>(pgvector/pgvector:pg16)")]
    APP --> RD[("Redis<br/>(redis:7-alpine)")]
    APP -.->|"spring.ai.openai.base-url"| LLM["MockWebServer<br/>(Simulated SSE Stream)"]
    APP -.->|"BeanPostProcessor"| EMB["Deterministic 768-dim<br/>EmbeddingModel"]
    APP -.->|"@MockBean"| SMTP["Mock JavaMailSender"]
```

---

## 2. Integration Test Cases

### 2.1 Application Context & Infrastructure Smoke (`RagHubApplicationTests`)

| Test ID | Test Method | Components Under Test | Preconditions / Setup | Action / Test Steps | Expected Outcome & Assertions | Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: |
| `INT-CTX-01` | `contextLoads` | Full Spring Boot context, PgVector schema init, Redis connection, Security filter chain | Testcontainers (`pgvector`, `redis`) running; `management.health.mail.enabled=false` | Boot full `@SpringBootTest(RANDOM_PORT)` context | Application context starts cleanly without bean wiring or schema initialization errors. | **Passed** |

---

### 2.2 Database Queries, Constraints & Cascades (`RepositoryIntegrationTest`)

| Test ID | Test Method | Components Under Test | Preconditions / Setup | Action / Test Steps | Expected Outcome & Assertions | Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: |
| `INT-DB-01` | `userRepository_enforcesUniqueConstraintsAndLookupQueries` | `UserRepository`, `User` entity, PostgreSQL `users` table | One saved `User` in PostgreSQL | 1. Query `existsByEmailOrUsername` (email hit, username hit, miss) and `findByEmail` (hit, miss).<br>2. Save & flush users with duplicate `email` and duplicate `username`. | Lookup queries return exact boolean/`Optional` matches; duplicate email and duplicate username both throw `DataIntegrityViolationException`. | **Passed** |
| `INT-DB-02` | `documentRepository_enforcesTenantScopingPaginationAndDelete` | `DocumentRepository`, `Document` entity, `TransactionTemplate` | 3 docs for `owner` (`alpha.txt`, `beta.pdf`, `gamma.docx`) + 1 doc for `other` | 1. Fetch `findByUserId(owner, PageRequest(0, 2, ASC fileName))`.<br>2. Call `findDocumentByIdAndUserId` and `deleteByIdAndUserId` as `other` vs `owner`.<br>3. Call `deleteByUserId(owner)` inside a transaction. | Page returns `totalElements=3`, `totalPages=2`, sorted items `["alpha.txt", "beta.pdf"]`. Cross-user lookup is empty and cross-user delete affects `0` rows; owner delete removes `1` row; `deleteByUserId` deletes remaining `2` owner docs while preserving `other`'s doc. | **Passed** |
| `INT-DB-03` | `chatMessageRepository_cursorPaginationAndParentLinkageWorkAgainstPostgres` | `ConversationRepository`, `ChatMessageRepository`, `User` / `Conversation` / `ChatMessage` cascades | 1 `Conversation` for `owner` with 4 ordered messages (`Q1 -> A1 -> Q2 -> A2`, `parentMessageId` linked) | 1. Check `existsByIdAndUserId` and `findByIdAndUserId` for `owner` vs `other`.<br>2. Query first page (`size=2`) via `findByConversationIdAndUserId`, then page 2 via `findByConversationIdAndUserIdAndCreatedAtBefore(cursor)`.<br>3. Query `findByIdAndConversationIdAndUserId` as `other` and `findByParentMessageId(u1)`.<br>4. Call `userRepository.deleteById(owner)`. | Page 1 returns `["A2", "Q2"]`; page 2 returns `["A1", "Q1"]`. Cross-user message lookup returns `null`; parent lookup resolves `A1`; deleting `owner` cascades to remove conversation and all messages. | **Passed** |

---

### 2.3 Transaction Rollbacks & `afterCommit` Synchronization Hooks (`TransactionAndRollbackIntegrationTest`)

| Test ID | Test Method | Components Under Test | Preconditions / Setup | Action / Test Steps | Expected Outcome & Assertions | Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: |
| `INT-TX-01` | `deleteConversation_afterCommitFiresOnCommit_andDoesNotFireOnRollback` | `ConversationService.deleteConversation`, `TransactionSynchronizationManager`, Postgres, Redis, `PgVectorStore` | Saved `Conversation`, `chat:history:{cid}` list in Redis, and `CACHE` vector with `conversationId` metadata in `vector_store` | 1. Execute `deleteConversation` inside `TransactionTemplate` with `status.setRollbackOnly()`.<br>2. Execute `deleteConversation` normally (commit). | **On rollback:** Postgres conversation, Redis list key, and PgVector row all remain intact (`afterCommit` did not fire).<br>**On commit:** Postgres conversation, Redis key, and PgVector row are all deleted. | **Passed** |
| `INT-TX-02` | `deleteMessage_afterCommitRemovesRedisAndVectorOnlyWhenCommitted` | `ConversationService.deleteMessage`, `TransactionSynchronizationManager`, Postgres, Redis, `PgVectorStore` | Saved `USER` (`Question A`) + child `ASSISTANT` (`Answer A`) messages, Redis list `["User: Question A", "Assistant: Answer A", "User: Question B"]`, and `CACHE` vector with `id=userMsgId` | 1. Execute `deleteMessage` inside `TransactionTemplate` with `status.setRollbackOnly()`.<br>2. Execute `deleteMessage` normally (commit). | **On rollback:** Both DB rows, all 3 Redis entries, and the vector remain intact.<br>**On commit:** Both DB rows are deleted, Redis list retains only `"User: Question B"`, and the `CACHE` vector is deleted. | **Passed** |
| `INT-TX-03` | `documentIngest_rollsBackDatabaseWhenBatchContainsUnsupportedFile` | `DocumentService.ingestFile` (`@Transactional`), `DocumentRepository` | Batch containing `[valid.txt (>500 chars), bad.exe]` | Invoke `documentService.ingestFile(userId, List.of(validFile, invalidFile))` | Throws `ApiException`; transaction rolls back completely so `0` `Document` rows are committed for `valid.txt`. | **Passed** |

---

### 2.4 Redis TTLs, Token Quota & Distributed Rate Limiting (`RedisAndQuotaIntegrationTest`)

| Test ID | Test Method | Components Under Test | Preconditions / Setup | Action / Test Steps | Expected Outcome & Assertions | Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: |
| `INT-RD-01` | `redisUtil_storesRefreshAndResetTokensWithExpectedTtlsAndDeletion` | `RedisUtil`, `RedisTemplate<String, String>` | Random `userId` and token strings | 1. Save refresh token, inspect value and TTL, then delete.<br>2. Save reset token, inspect value and TTL, then delete. | `refreshToken:{userId}` stores token with TTL `> 6 days` and returns `null` after delete. `resetToken:{token}` stores `userId` with TTL `60s..905s` (~15m) and returns `null` after delete. | **Passed** |
| `INT-RD-02` | `tokenUsageLimitQuota_incrementsAtomicallyEnforcesOneMillionBoundaryAndDeletes` | `TokenUsageLimitQuota`, `ReactiveRedisTemplate<String, Long>` | Fresh `userId` (no `USER:USAGE:{userId}` key) | 1. Check initial quota (`surpasedTokenUsageLimitQuota`).<br>2. Increment by `999,999`, check TTL and limit.<br>3. Increment by `+1` to `1,000,000`, check limit.<br>4. Call `deleteUserLimitToken` and re-check limit. | Initial = `false`; at `999,999`, TTL `>= 29 days` and limit = `false`; at `1,000,000`, limit = `true`; after delete, returns `1L` deleted and limit resets to `false`. | **Passed** |
| `INT-RD-03` | `ipRateLimitingFilter_persistsBucketStateInRedisAndReturns429OnEleventhCall` | `IpRateLimitingFilter`, `RateLimitHandler`, Bucket4j `LettuceBasedProxyManager`, Redis | Unique simulated `X-Forwarded-For` IP (`203.0.113.x`) | Send `11` sequential `GET /actuator/info` requests via `TestRestTemplate` with the same `X-Forwarded-For` header | Requests `1..10` return `200 OK` with `X-Rate-Limit-Remaining` decrementing `9 -> 0`; Redis contains `rate_limit:ip:{ip}`; request `11` returns `429 TOO_MANY_REQUESTS` with `X-Rate-Limit-Retry-After-Seconds`. | **Passed** |

---

### 2.5 PgVector & End-to-End Mocked External APIs (`RagPgVectorAndMockedApisIntegrationTest`)

| Test ID | Test Method | Components Under Test | Preconditions / Setup | Action / Test Steps | Expected Outcome & Assertions | Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: |
| `INT-RAG-01` | `documentService_persistsVectorsInPgVectorAndDeletesScopedToUser` | `DocumentService`, `ProcessSingleFileUtil`, `PgVectorStore`, `DeterministicEmbeddingModel` | Two users (`userA`, `userB`) each ingest a `.txt` file with the identical filename `"shared_name.txt"` | 1. Ingest both files and query `PgVectorStore` (`type=NORMAL`) per user.<br>2. Delete `userA`'s document via `findMyDocumentAndDelete`.<br>3. Re-query `PgVectorStore` for both users. | Both users' chunks are persisted as `COMPLETED` with `type=NORMAL` metadata. Deleting `userA`'s document removes `userA`'s vectors while preserving `userB`'s vectors for the same filename. | **Passed** |
| `INT-RAG-02` | `chatService_streamsMockedLlmPersistsMessagesUpdatesQuotaHistoryAndHitsSemanticCache` | `ChatService`, `AiWbClient`, `SaveToCacheUtil` (`@Async`), `PgVectorStore`, `ChatMessageRepository`, `RedisTemplate`, `MockWebServer` | User with ingested `quantum.txt` and open `Conversation`; `MockWebServer` enqueued with 2 SSE `delta` chunks + `usage` (`total_tokens=20`) + `[DONE]` | 1. Call `chatService.processIntialMessage` (cache miss) and verify via `StepVerifier`.<br>2. Inspect Postgres messages, Redis `chat:history:{cid}`, `USER:USAGE:{userId}`, and poll for `@Async` `CACHE` vector.<br>3. Re-send identical query (cache hit).<br>4. Call `deleteMycachedAnswers(userId)`. | **Miss:** Emits `sources` + 2 `delta` events; `MockWebServer` request count `+1`; DB saves `USER` + linked `ASSISTANT` rows; Redis history has 2 entries; usage = `"20"`; `CACHE` vector created.<br>**Hit:** Streams `sources` + `delta` with **0** additional requests to `MockWebServer`.<br>**Clear:** `CACHE` vectors removed. | **Passed** |
| `INT-API-03` | `forgotAndResetPassword_usesMockedSmtpAndUpdatesPasswordHashInPostgres` | `authService`, `EmailService`, `RedisUtil`, `UserRepository`, `PasswordEncoder`, `@MockBean JavaMailSender` | Saved `User` with initial BCrypt hash | 1. Call `authService.processForgotPassword(email)`.<br>2. Capture `SimpleMailMessage` via Mockito and extract `?token=...`.<br>3. Verify Redis `resetToken:{token}`, then call `processResetPassword(token, "BrandNew1!", "BrandNew1!")`. | Mock `JavaMailSender.send` receives email with reset token; Redis stores `userId` under `resetToken:{token}`; after reset, DB `passwordHash` matches `"BrandNew1!"` and Redis reset token is deleted. | **Passed** |

---

## 3. Execution Command

To run the full integration test suite (requires Docker running for Testcontainers; stop any active `./gradlew bootRun` first so Gradle file locks don't contend):

```bash
./gradlew test
```

Gradle outputs the HTML test report at `build/reports/tests/test/index.html`.
