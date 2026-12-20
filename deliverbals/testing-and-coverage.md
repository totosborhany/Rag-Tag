# Automated Testing, TDD/ATDD/BDD & Code Coverage

---

## 1. Automated Test Levels, Commands & Actual Execution Results

All **25** test classes remain in `src/test/java/dev/totos/rag_hub/` (see also [../TESTING.md](../TESTING.md) for Modules 1–3 details). Full post-fix run executed via `./gradlew clean test jacocoTestReport --no-daemon` against JDK 21 and Docker Testcontainers (`pgvector/pgvector:pg16`, `redis:7-alpine`):

| Test Level / Gradle Task | Tag Filter | Test Classes | Executed | Passed | Failed | Skipped |
|---|---|---:|---:|---:|---:|---:|
| **Full Suite (`./gradlew clean test jacocoTestReport`)** | excludes `known-defect` | **25** | **376** | **376** | 0 | 0 |
| Unit (`./gradlew unitTest`) | `unit` (minus `known-defect`) | 20 | **330** | **330** | 0 | 0 |
| Repository (`./gradlew repositoryTest`) | `repository` | 1 | **15** | **15** | 0 | 0 |
| WebMvc Slice (`./gradlew webMvcTest`) | `webmvc` | 1 | **19** | **19** | 0 | 0 |
| Integration (`./gradlew integrationTest`) | `integration` | 3 | **12** | **12** | 0 | 0 |
| Defect Tracking (`./gradlew defectTest`) | `known-defect` | 0 | **0** *(all 6 fixed & promoted)* | 0 | 0 | 0 |

**Arithmetic verification:** `330 + 15 + 19 + 12 = 376` tests. Full raw execution log: [evidence/regression-test-run.log](evidence/regression-test-run.log).

### Test Classes by Level (25 Classes, 376 Tests)
- **Unit (`@Tag("unit")`, 20 classes, 330 tests):** `AuthControllerTest` (19), `DocumentControllerTest` (15), `UserControllerTest` (8), `AuthRequestValidationTest` (55), `ChatRequestValidationTest` (11), `UserRequestValidationTest` (21), `JwtAuthenticationFilterTest` (21), `IpRateLimitingFilterTest` (4), `GlobalExceptionHandlerTest` (9), `AuthServiceTest` (16), `ChatServiceTest` (10 — Reactor `StepVerifier` + embedded HTTP SSE server), `ConversationServiceTest` (24), `DocumentServiceTest` (25), `JwtServiceTest` (21), `TokenUsageLimitQuotaTest` (12 — Reactor `StepVerifier`), `UserServiceTest` (23), `CookieUtilsTest` (8), `ProcessSingleFileUtilTest` (15 — real Tika), `RedisUtilTest` (10), `SaveToCacheUtilTest` (3).
- **Repository (`@Tag("repository")`, 1 class, 15 tests):** `ConversationAndChatMessageRepositoryTest` (`@DataJpaTest` + PostgreSQL 16).
- **WebMvc Slice (`@Tag("webmvc")`, 1 class, 19 tests):** `ConversationControllerWebMvcTest` (`@WebMvcTest` + Spring Security).
- **Integration (`@Tag("integration")`, 3 classes, 12 tests):** `ConversationManagementIntegrationTest` (7, PostgreSQL + PgVector + Redis), `RateLimitingAndErrorHandlingIntegrationTest` (4, real Redis Bucket4j + Resilience4j + PgVector `/cache` + `GlobalExceptionHandler`), `RagHubApplicationTests` (1).

---

## 2. TDD Git History Evidence

Key repository commits (from `git log`):
- `3d492a8` – `10043a1` (`2026-07-23` to `2026-12-01`, `totosborhany`): Core backend implementation (built test-after, not strict test-first TDD).
- `4e10dbd` (`2026-12-19`, `totosborhany`): Added SUT documentation PDF, proposal, architecture diagram, Docker setup, and initial `JwtAuthenticationFilterTest`.
- `a9c7979` (`2026-12-20`, `Mazen7atem`): Added 234 unit tests for Modules 1–3 plus 6 failing `@Tag("known-defect")` tests (**RED** phase for D1–D6).
- `2e80873`, `cbc79a3`, `2456f39` (`2026-12-20`, `totosborhany`): Added 4-layer Module 4 test suite, `SharedTestContainers`, Testcontainers `1.21.4`.
- *Current working tree (uncommitted):* Completed the **Red → Green → Regression** cycle for D1–D6, added Modules 5 & 6 test suites (53 tests across 7 classes), standardized Gradle tasks/JaCoCo, and verified **376/376** passing.

---

## 3. ATDD Acceptance Cases & BDD Scenarios

### Acceptance Criteria (ATDD)
| ID | Req. | Acceptance Criterion | Automated Verification | Status |
|---|---|---|---|---|
| **ATDD-1** | 1, 3, 4 | Strong password accepts standard special chars (D6), same-second refresh rotates `jti` (D2), logout clears cookies on original paths (D1) | `AuthRequestValidationTest`, `JwtServiceTest`, `CookieUtilsTest`, `AuthControllerTest` | **Passed** |
| **ATDD-2** | 10, 11 | Empty files and mixed invalid batches fail with `400` before embedding (D3, D4); long files split into multiple chunks (D5) | `DocumentControllerTest`, `DocumentServiceTest`, `ProcessSingleFileUtilTest` | **Passed** |
| **ATDD-3** | 15, 16 | User A creates/lists/views/deletes conversations with PostgreSQL, Redis, and PgVector cleanup; User B blocked (`404`/empty); rollback skips cleanup | `ConversationManagementIntegrationTest` | **Passed** |
| **ATDD-4** | 17 | Cursor pagination enforces limits `1..100` (`0`/`101` → `400`) and traverses all pages in DESC order with accurate `hasNext`/`nextCursor` and zero duplicates | `ConversationManagementIntegrationTest`, `ConversationAndChatMessageRepositoryTest` | **Passed** |
| **ATDD-5** | 18 | Deleting `USER` message cascades to paired `ASSISTANT` + Redis + PgVector; deleting `ASSISTANT` directly returns `403` with zero side effects | `ConversationManagementIntegrationTest`, `ConversationControllerWebMvcTest` | **Passed** |
| **ATDD-6** | 19–23 | Semantic cache hit (`>=0.93`) skips quota; cache miss streams SSE (`sources` → `delta`) and trims Redis history to 10 items; empty context returns `404`; quota enforces `1,000,000` limit with 30-day TTL; manual `/cache` clear deletes only `CACHE` vectors | `ChatRequestValidationTest`, `ChatServiceTest`, `TokenUsageLimitQuotaTest`, `SaveToCacheUtilTest`, `RateLimitingAndErrorHandlingIntegrationTest` | **Passed** |
| **ATDD-7** | 24, 25 | Bucket4j allows 10 req/min per IP and rejects 11th with `429`; Resilience4j `ragLlmLimiter` allows 5/60s and triggers `429` fallback on 6th; `GlobalExceptionHandler` returns structured JSON errors | `IpRateLimitingFilterTest`, `GlobalExceptionHandlerTest`, `RateLimitingAndErrorHandlingIntegrationTest` | **Passed** |

### Representative BDD Scenarios (Gherkin)
*(Specification-level scenarios mapped to JUnit 5 tests above; executable Cucumber runner is **PENDING** if required.)*

```gherkin
Feature: Conversation, RAG Chat & Rate Limiting (Req 15-25)

  Scenario: Deleting a USER message cascades while ASSISTANT deletion is forbidden
    Given User A owns a USER message paired with an ASSISTANT reply in PostgreSQL, Redis, and PgVector
    When User A sends DELETE for the ASSISTANT message
    Then the API returns 403 and PostgreSQL, Redis, and PgVector remain unmodified
    When User A sends DELETE for the USER message
    Then the API returns 204 and both messages, Redis entries, and PgVector cache entry are removed

  Scenario: Semantic cache hit skips quota while per-IP rate limiting enforces 10 req/min
    Given a cached answer with similarity >= 0.93 exists in PgVector for User A
    When User A sends a matching prompt
    Then SSE emits sources followed by delta without consuming monthly token quota
    And when any IP exceeds 10 requests in one minute, the 11th request returns HTTP 429
```

---

## 4. Initial vs Final JaCoCo Code Coverage

Raw CSV files: [evidence/jacoco-initial.csv](evidence/jacoco-initial.csv) (pre-fix, Modules 1–4) and [evidence/jacoco-final.csv](evidence/jacoco-final.csv) (post-fix, all 6 modules). JaCoCo aggregates all `build/jacoco/*.exec` files so no module is silently omitted.

### Overall Summary
| Metric | Initial (Pre-Fix) | Final (All 6 Modules) | Change |
|---|---:|---:|---:|
| **Instructions** | 3,309 / 4,661 (**70.99%**) | 4,423 / 4,704 (**94.03%**) | +1,114 (**+23.04%**) |
| **Branches** | 134 / 192 (**69.79%**) | 176 / 194 (**90.72%**) | +42 (**+20.93%**) |
| **Lines** | 750 / 1,028 (**72.96%**) | 975 / 1,041 (**93.66%**) | +225 (**+20.70%**) |
| **Methods** | 209 / 267 (**78.28%**) | 242 / 267 (**90.64%**) | +33 (**+12.36%**) |

### Per-Module Final Coverage Highlights
- **100% line coverage** across all core services, utilities, filters, handlers, and controllers:
  - Module 1: `AuthController` (`49/49`), `authService` (`37/37`), `JwtService` (`38/38`), `CookieUtils` (`29/29`), `RedisUtil` (`15/15`), `JwtAuthenticationFilter` (`26/26`), `DelegatingAuthenticationEntryPoint` (`5/5`).
  - Module 2: `UserController` (`28/28`), `UserService` (`44/44`, `34/34` branches).
  - Module 3: `DocumentController` (`42/42`), `DocumentService` (`50/50`, `18/18` branches), `ProcessSingleFileUtil` (`27/27`).
  - Module 4: `ConversationService` (`91/91` incl. both `TransactionSynchronization` callbacks, `20/20` branches).
  - Module 5: `TokenUsageLimitQuota` (`23/23`, `10/10` branches), `SaveToCacheUtil` (`18/18`), `ChatRequest` (`1/1`), `ChatService` (`165/168` = **`98.2%`**).
  - Module 6: `IpRateLimitingFilter` (`22/22`, `2/2` branches), `RateLimitHandler` (`7/7`), `GlobalExceptionHandler` (`44/44`, `2/2` branches).
- **Remaining Uncovered Lines (~6.3%):** `GeminiEmbeddingConfig.GeminiEmbeddingModel` (live Gemini REST call, stubbed in tests), `EmailService` (SMTP sender, `1/11`), `ConversationController#sendChatMessage` SSE wrapper (`5` lines), and unused entity getters/setters.
