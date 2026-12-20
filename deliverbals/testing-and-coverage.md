# Automated Testing, TDD/ATDD/BDD & Code Coverage

---

## 0. Current Status (2026-12-20, after Modules 5–6)

| Gradle Command | Executed | Passed | Failed | Skipped |
|---|---:|---:|---:|---:|
| `./gradlew clean test jacocoTestReport --no-daemon` | **397** | **397** | 0 | 0 |
| `unit` / `repository` / `webmvc` / `integration` | 340 / 15 / 30 / 12 | all | 0 | 0 |
| `./gradlew defectTest` | 1 | 0 | 1 (**D14**, expected) | 0 |

- **New since the 323-test baseline:** `ChatServiceTest`, `TokenUsageLimitQuotaTest`, `SaveToCacheUtilTest`, `ChatRequestValidationTest`, `IpRateLimitingFilterTest`, `GlobalExceptionHandlerTest`, `RateLimitingAndErrorHandlingIntegrationTest`, plus `EmailServiceTest` (3, Req 5), `GeminiEmbeddingModelTest` (7, Req 11/20, `MockRestServiceServer`) and the `ChatAndCacheEndpoints` WebMvc group (11, Req 19/22/24/25: SSE `sources`→`delta` order, prompt BVA `0/1/500/501`, `401`, `429` fallback event, stream error, `DELETE /cache`).
- **Coverage (JaCoCo, all `*.exec`):** instructions **97.81%** (4,601/4,704), branches **94.33%** (183/194), lines **97.21%** (1,012/1,041), methods **92.88%** (248/267). `EmailService`, `GeminiEmbeddingModel` and `ConversationController` are now at 100% line coverage. Raw CSV: [evidence/jacoco-modules5-6.csv](evidence/jacoco-modules5-6.csv); log: [evidence/regression-test-run-modules5-6.log](evidence/regression-test-run-modules5-6.log).
- **Test-profile fix (ENV-2):** `application-test.properties` now defines `spring.ai.openai.base-url`, chat model, Resilience4j `ragLlmLimiter`, mail and multipart keys. Before this, every `@SpringBootTest` failed on a clean checkout because it silently relied on the gitignored `src/main/resources/application.properties`.
- **Build fix:** `jacocoTestReport` now declares `mustRunAfter tasks.withType(Test)`, so combined runs such as `./gradlew unitTest webMvcTest` no longer fail Gradle 9 task validation.

*Sections 1–4 below record the original 323-test baseline (Modules 1–4) and are kept for the initial-vs-final comparison.*

---

## 1. Automated Test Levels, Commands & Actual Execution Results

All 18 test classes remain in `src/test/java/dev/totos/rag_hub/` (see also [../TESTING.md](../TESTING.md) for Modules 1–3 details). Every command below was executed post-fix against JDK 21 and Docker Testcontainers (`pgvector/pgvector:pg16`, `redis:7-alpine`):

| Gradle Command | Tag Filter | Test Classes | Executed | Passed | Failed | Skipped |
|---|---|---:|---:|---:|---:|---:|
| `./gradlew clean test jacocoTestReport --no-daemon` | excludes `known-defect` | 18 | **323** | **323** | 0 | 0 |
| `./gradlew unitTest --no-daemon --rerun-tasks` | `unit` (minus `known-defect`) | 14 | **281** | **281** | 0 | 0 |
| `./gradlew repositoryTest --no-daemon --rerun-tasks` | `repository` | 1 | **15** | **15** | 0 | 0 |
| `./gradlew webMvcTest --no-daemon --rerun-tasks` | `webmvc` | 1 | **19** | **19** | 0 | 0 |
| `./gradlew integrationTest --no-daemon --rerun-tasks` | `integration` | 2 | **8** | **8** | 0 | 0 |
| `./gradlew defectTest --no-daemon --rerun-tasks` | `known-defect` | 0 | **0** *(all 6 fixed & promoted)* | 0 | 0 | 0 |

**Arithmetic verification:** `281 + 15 + 19 + 8 = 323` tests. Full raw execution log: [evidence/regression-test-run.log](evidence/regression-test-run.log).

### Test Classes by Level
- **Unit (`@Tag("unit")`, 14 classes, 281 tests):** `AuthControllerTest` (19), `DocumentControllerTest` (15), `UserControllerTest` (8), `AuthRequestValidationTest` (55), `UserRequestValidationTest` (21), `JwtAuthenticationFilterTest` (21), `AuthServiceTest` (16), `ConversationServiceTest` (24), `DocumentServiceTest` (25), `JwtServiceTest` (21), `UserServiceTest` (23), `CookieUtilsTest` (8), `ProcessSingleFileUtilTest` (15 — real Tika), `RedisUtilTest` (10).
- **Repository (`@Tag("repository")`, 1 class, 15 tests):** `ConversationAndChatMessageRepositoryTest` (`@DataJpaTest` + PostgreSQL 16).
- **WebMvc Slice (`@Tag("webmvc")`, 1 class, 19 tests):** `ConversationControllerWebMvcTest` (`@WebMvcTest` + Spring Security).
- **Integration (`@Tag("integration")`, 2 classes, 8 tests):** `ConversationManagementIntegrationTest` (7, PostgreSQL + PgVector + Redis), `RagHubApplicationTests` (1).

---

## 2. TDD Git History Evidence

Key repository commits (from `git log`):
- `3d492a8` – `10043a1` (`2026-07-23` to `2026-12-01`, `totosborhany`): Core backend implementation (built test-after, not strict test-first TDD).
- `4e10dbd` (`2026-12-19`, `totosborhany`): Added SUT documentation PDF, proposal, architecture diagram, Docker setup, and initial `JwtAuthenticationFilterTest`.
- `a9c7979` (`2026-12-20`, `Mazen7atem`): Added 234 unit tests for Modules 1–3 plus 6 failing `@Tag("known-defect")` tests (**RED** phase for D1–D6).
- `2e80873`, `cbc79a3`, `2456f39` (`2026-12-20`, `totosborhany`): Added 4-layer Module 4 test suite, `SharedTestContainers`, Testcontainers `1.21.4`.
- *Current working tree (uncommitted):* Completed the **Red → Green → Regression** cycle for D1–D6 (preserved pre-fix failures → minimal production fixes → 10/10 confirmation → promoted to permanent regression suite → 323/323 green) and standardized Gradle tasks/JaCoCo.

---

## 3. ATDD Acceptance Cases & BDD Scenarios

### Key Acceptance Criteria (ATDD)
| ID | Req. | Acceptance Criterion | Automated Verification | Status |
|---|---|---|---|---|
| **ATDD-1** | 1, 3, 4 | Strong password accepts standard special chars (D6), same-second refresh rotates `jti` (D2), logout clears cookies on original paths (D1) | `AuthRequestValidationTest`, `JwtServiceTest`, `CookieUtilsTest`, `AuthControllerTest` | **Passed** |
| **ATDD-2** | 10, 11 | Empty files and mixed invalid batches fail with `400` before embedding (D3, D4); long files split into multiple chunks (D5) | `DocumentControllerTest`, `DocumentServiceTest`, `ProcessSingleFileUtilTest` | **Passed** |
| **ATDD-3** | 15, 16 | User A creates/lists/views/deletes conversations with PostgreSQL, Redis, and PgVector cleanup; User B blocked (`404`/empty); rollback skips cleanup | `ConversationManagementIntegrationTest` | **Passed** |
| **ATDD-4** | 17 | Cursor pagination enforces limits `1..100` (`0`/`101` → `400`) and traverses all pages in DESC order with accurate `hasNext`/`nextCursor` and zero duplicates | `ConversationManagementIntegrationTest`, `ConversationAndChatMessageRepositoryTest` | **Passed** |
| **ATDD-5** | 18 | Deleting `USER` message cascades to paired `ASSISTANT` + Redis + PgVector; deleting `ASSISTANT` directly returns `403` with zero side effects | `ConversationManagementIntegrationTest`, `ConversationControllerWebMvcTest` | **Passed** |
| **ATDD-6** | 19–24 | SSE RAG streaming, semantic cache hit, 1M token quota, Bucket4j & Resilience4j `429` | *Not yet implemented* | **PENDING** |

### Representative BDD Scenarios (Gherkin)
*(Specification-level scenarios mapped to JUnit 5 tests above; executable Cucumber runner is **PENDING** if required.)*

```gherkin
Feature: Conversation & Message Management (Req 15-18)

  Scenario: Cross-user ownership isolation
    Given User A creates a conversation titled "Alice Private Research"
    When User B requests GET or DELETE on User A's conversation
    Then the API returns 404 and User A's conversation remains intact

  Scenario: Deleting a USER message cascades while ASSISTANT deletion is forbidden
    Given User A owns a USER message paired with an ASSISTANT reply in PostgreSQL, Redis, and PgVector
    When User A sends DELETE for the ASSISTANT message
    Then the API returns 403 and PostgreSQL, Redis, and PgVector remain unmodified
    When User A sends DELETE for the USER message
    Then the API returns 204 and both messages, Redis entries, and PgVector cache entry are removed
```

---

## 4. Initial vs Final JaCoCo Code Coverage

Raw CSV files: [evidence/jacoco-initial.csv](evidence/jacoco-initial.csv) (pre-fix) and [evidence/jacoco-final.csv](evidence/jacoco-final.csv) (post-fix). JaCoCo aggregates all `build/jacoco/*.exec` files so no module is silently omitted.

### Overall Summary
| Metric | Initial (Pre-Fix) | Final (Post-Fix) | Change |
|---|---:|---:|---:|
| **Instructions** | 3,309 / 4,661 (**70.99%**) | 3,352 / 4,704 (**71.26%**) | +43 (+0.27%) |
| **Branches** | 134 / 192 (**69.79%**) | 136 / 194 (**70.10%**) | +2 (+0.31%) |
| **Lines** | 750 / 1,028 (**72.96%**) | 763 / 1,041 (**73.29%**) | +13 (+0.33%) |
| **Methods** | 209 / 267 (**78.28%**) | 209 / 267 (**78.28%**) | 0 |

### Per-Module Final Coverage Highlights
- **100% line coverage** on every tested Modules 1–4 service, utility, security filter, and controller: `ConversationService` (`91/91` lines incl. both `TransactionSynchronization` callbacks, `20/20` branches), `DocumentService` (`50/50`, `18/18` branches), `ProcessSingleFileUtil` (`27/27`), `UserService` (`44/44`, `34/34` branches), `authService` (`37/37`), `JwtService` (`38/38`), `CookieUtils` (`29/29`), `RedisUtil` (`15/15`), `JwtAuthenticationFilter` (`26/26`), `AuthController` (`49/49`), `UserController` (`28/28`), `DocumentController` (`42/42`).
- **`ConversationController`:** `29/37` lines (`78.4%`) — 100% of Req 15–18 endpoints covered; the 8 uncovered lines are `sendChatMessage` and `deleteConversationCache` (Module 5).
- **Primary Uncovered Code (Pending Modules 5–6):** `ChatService` (`12/168` lines, `7.1%`), `TokenUsageLimitQuota` (`4/23`, `17.4%`), `SaveToCacheUtil` (`4/18`, `22.2%`), `EmailService` (`1/11`, `9.1%`), `GlobalExceptionHandler` (`28/44`, `63.6%`), and `IpRateLimitingFilter`/`RateLimitHandler` `429` path (`23/29`, `79.3%`).
