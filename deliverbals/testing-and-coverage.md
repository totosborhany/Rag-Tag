# Automated Testing, TDD/ATDD/BDD & Code Coverage

---

## 1. Automated Test Levels, Commands & Actual Execution Results

All **30** concrete test classes (plus `AbstractIntegrationTest`) live in `src/test/java/dev/totos/rag_hub/` (see also [../TESTING.md](../TESTING.md) for Modules 1–3 and [../INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) for PR #5 integration details). **Note:** the archived [evidence/regression-test-run.log](evidence/regression-test-run.log) and [evidence/jacoco-final.csv](evidence/jacoco-final.csv) reflect the pre-PR #5 full run (**26 classes / 408 tests**); after PR #5 (`cd613ad`) merged, the repo holds **30 concrete classes / 420 JUnit tests** (`integration`: 12 -> 24). Re-run `./gradlew clean test jacocoTestReport --no-daemon` with Docker to refresh those two archived files.

| Test Level / Gradle Task | Tag Filter | Test Classes (Source) | Source Count | Archived Pre-PR #5 Log | Passed | Failed | Skipped |
|---|---|---:|---:|---:|---:|---:|---:|
| **Full Suite (`./gradlew clean test jacocoTestReport`)** | excludes `known-defect` | **30** | **420** | **408** | 408 | 0 | 0 |
| Unit (`./gradlew unitTest`) | `unit` (minus `known-defect`) | 21 | **362** | **362** | 362 | 0 | 0 |
| Repository (`./gradlew repositoryTest`) | `repository` | 1 | **15** | **15** | 15 | 0 | 0 |
| WebMvc Slice (`./gradlew webMvcTest`) | `webmvc` | 1 | **19** | **19** | 19 | 0 | 0 |
| Integration (`./gradlew integrationTest`) | `integration` | **7** | **24** | **12** | 12 | 0 | 0 |
| **System / black-box** (`pytest blackbox_tests -m "not rag"`, server running) | `pytest` markers, minus `rag` | 8 files | **82** (+16 `rag` deselected) | **82** | **78** | **4** | 0 |
| Defect Tracking (`./gradlew defectTest`) | `known-defect` | 0 | **0** *(all 6 fixed & promoted)* | 0 | 0 | 0 | 0 |

**Arithmetic verification:** Archived log: `362 + 15 + 19 + 12 = 408` tests. Current source (after PR #5): `362 + 15 + 19 + 24 = 420` tests. The JUnit suite is separate from the system-level `pytest` suite. Its 4 failures are real findings (D9, D16, D17) plus one test-oracle error; see [defects-and-regression.md §4](defects-and-regression.md#4-black-box-system-level-findings). Evidence: [log](evidence/blackbox/pytest-run.log), [HTML report](evidence/blackbox/report.html). Archived JUnit execution log: [evidence/regression-test-run.log](evidence/regression-test-run.log).

### Test Classes by Level (30 Concrete Classes, 420 Tests)
- **Unit (`@Tag("unit")`, 21 classes, 362 tests):** `AuthControllerTest` (20), `ConversationControllerTest` (24 — incl. SSE chat endpoint via `StepVerifier`), `DocumentControllerTest` (15), `UserControllerTest` (8), `AuthRequestValidationTest` (55), `ChatRequestValidationTest` (11), `UserRequestValidationTest` (21), `JwtAuthenticationFilterTest` (21), `IpRateLimitingFilterTest` (4), `GlobalExceptionHandlerTest` (9), `AuthServiceTest` (16), `ChatServiceTest` (15 — Reactor `StepVerifier` + embedded HTTP SSE server), `ConversationServiceTest` (24), `DocumentServiceTest` (25), `JwtServiceTest` (21), `TokenUsageLimitQuotaTest` (12 — Reactor `StepVerifier`), `UserServiceTest` (23), `CookieUtilsTest` (8), `ProcessSingleFileUtilTest` (16 — real Tika), `RedisUtilTest` (10), `SaveToCacheUtilTest` (4).
- **Repository (`@Tag("repository")`, 1 class, 15 tests):** `ConversationAndChatMessageRepositoryTest` (`@DataJpaTest` + PostgreSQL 16).
- **WebMvc Slice (`@Tag("webmvc")`, 1 class, 19 tests):** `ConversationControllerWebMvcTest` (`@WebMvcTest` + Spring Security).
- **System / black-box (`pytest` + `httpx`, 8 files, 98 tests incl. 16 `rag`):** [`blackbox_tests/`](../blackbox_tests/) by Amr Mahmoud. It runs over HTTP/SSE against a running server, with EP/BVA (`test_*_ep_bva.py`, `test_rate_limit_bva.py`) and state-transition tests (`test_*_state_transitions.py`). Specification: [TEST_SPECIFICATION.md](../blackbox_tests/TEST_SPECIFICATION.md). It also runs in CI as the `blackbox` job.
- **Integration (`@Tag("integration")`, 7 classes, 24 tests):** `ConversationManagementIntegrationTest` (7, PostgreSQL + PgVector + Redis), `RateLimitingAndErrorHandlingIntegrationTest` (4, real Redis Bucket4j + Resilience4j + PgVector `/cache` + `GlobalExceptionHandler`), `RagHubApplicationTests` (1), plus 4 classes added in PR #5 (`cd613ad`, extending `AbstractIntegrationTest`): `RepositoryIntegrationTest` (3), `TransactionAndRollbackIntegrationTest` (3), `RedisAndQuotaIntegrationTest` (3), `RagPgVectorAndMockedApisIntegrationTest` (3, incl. `MockWebServer` SSE + mocked `JavaMailSender`).

---

## 2. TDD Git History Evidence

Key repository commits (from `git log`):
- `3d492a8` – `10043a1` (`2026-07-23` to `2026-12-01`, `totosborhany`): Core backend implementation (built test-after, not strict test-first TDD).
- `4e10dbd` (`2026-12-19`, `totosborhany`): Added SUT documentation PDF, proposal, architecture diagram, Docker setup, and initial `JwtAuthenticationFilterTest`.
- `a9c7979` (`2026-12-20`, `Mazen7atem`): Added 234 unit tests for Modules 1–3 plus 6 failing `@Tag("known-defect")` tests (**RED** phase for D1–D6).
- `2e80873`, `cbc79a3`, `2456f39` (`2026-12-20`, `totosborhany`): Added 4-layer Module 4 test suite, `SharedTestContainers`, Testcontainers `1.21.4`.
- `9cdfe43`, `701d549` (`2026-12-20`, `totosborhany`): Completed the **Red → Green → Regression** cycle for D1–D6, added Modules 5 & 6 test suites (53 tests across 7 classes), standardized Gradle tasks/JaCoCo, added the CI workflow, and verified **376/376** passing.
- `05307e3`, `e72e03d` (`2026-12-20`, `Mazen7atem`, PR #3): Unit gap closure. Added `ConversationControllerTest` (24) plus 8 branch-gap tests in `ChatServiceTest`, `AuthControllerTest`, `SaveToCacheUtilTest` and `ProcessSingleFileUtilTest`, bringing the suite to **408/408** passing.
- `8c8c114`, `6ac5a6b`, `dc1dd73`, `2cb3711`, `596224a`, `cd613ad` (`2026-12-20`, `Amr`, PR #5): Merged Spring Boot integration suite (12 tests across 4 classes, Testcontainers reuse, `MockWebServer`, mocked `JavaMailSender`, plus CI `blackbox` job and loopback source-IP isolation), bringing the source suite to **420** JUnit tests across **30** concrete classes.
- `4540df4`, `55e0764`, `588601b`, `913e153` (`2026-12-20`, `Mazen7atem`, PR #6): Added Checkstyle/PMD/SpotBugs static analysis, performance workloads/raw data/charts, black-box run evidence, and deliverables updates for D14-D17.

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
| **Instructions** | 3,309 / 4,661 (**70.99%**) | 4,485 / 4,704 (**95.34%**) | +1,176 (**+24.35%**) |
| **Branches** | 134 / 192 (**69.79%**) | 183 / 194 (**94.33%**) | +49 (**+24.54%**) |
| **Lines** | 750 / 1,028 (**72.96%**) | 983 / 1,041 (**94.43%**) | +233 (**+21.47%**) |
| **Methods** | 209 / 267 (**78.28%**) | 248 / 267 (**92.88%**) | +39 (**+14.61%**) |

### Per-Module Final Coverage Highlights
- **100% line coverage** across all core services, utilities, filters, handlers, and controllers:
  - Module 1: `AuthController` (`49/49`), `authService` (`37/37`), `JwtService` (`38/38`), `CookieUtils` (`29/29`), `RedisUtil` (`15/15`), `JwtAuthenticationFilter` (`26/26`), `DelegatingAuthenticationEntryPoint` (`5/5`).
  - Module 2: `UserController` (`28/28`), `UserService` (`44/44`, `34/34` branches).
  - Module 3: `DocumentController` (`42/42`), `DocumentService` (`50/50`, `18/18` branches), `ProcessSingleFileUtil` (`27/27`, `8/8` branches).
  - Module 4: `ConversationService` (`91/91` incl. both `TransactionSynchronization` callbacks, `20/20` branches), `ConversationController` (`37/37`).
  - Module 5: `TokenUsageLimitQuota` (`23/23`, `10/10` branches), `SaveToCacheUtil` (`18/18`, `10/10` branches), `ChatRequest` (`1/1`), `ChatService` (`168/168`, `23/26` branches — the 3 missed branches are unreachable: `context == null` after `Collectors.joining`, `historyList == null` after `collectList()`, and `text != null` after `mapNotNull`).
  - Module 6: `IpRateLimitingFilter` (`22/22`, `2/2` branches), `RateLimitHandler` (`7/7`), `GlobalExceptionHandler` (`44/44`, `2/2` branches).
- **Remaining Uncovered Lines (~5.6% in pre-PR #5 CSV):** `GeminiEmbeddingConfig.GeminiEmbeddingModel` (live Gemini REST call, stubbed in tests), `EmailService` (SMTP sender, `1/11` in pre-PR #5 CSV; now exercised via mocked `JavaMailSender` in PR #5's `RagPgVectorAndMockedApisIntegrationTest`), and unused entity getters/setters.
- **Known limitation:** the semantic-cache similarity boundary (`0.929` vs `0.93`) is only verified as the configured `SearchRequest` threshold; mocked unit tests cannot exercise real vector similarity.
