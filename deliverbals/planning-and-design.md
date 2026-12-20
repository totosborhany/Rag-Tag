# Planning, Architecture, Risk Register & Review Findings

**Official References:** [CSC411_SUT_Documentation_RAG_Hub.pdf](../docs/CSC411_SUT_Documentation_RAG_Hub.pdf) | [TERM_PROJECT_PROPOSAL.md](../TERM_PROJECT_PROPOSAL.md) | [architecture-diagram.png](../architecture-diagram.png)

---

## 1. Test Plan

### Scope & Strategy
- **SUT:** RAG Hub (`dev.totos.rag_hub`, Java 21, Spring Boot 3.3.5, Spring AI `1.0.0-M6`, PostgreSQL 16 + `pgvector`, Redis 7).
- **Test Levels & Gradle Tasks:**
  - **Unit (`./gradlew unitTest`, `@Tag("unit")`):** Isolated JUnit 5 + Mockito + AssertJ tests (EP, BVA, State Transition, white-box branch testing; real Apache Tika/PDFBox/POI in `ProcessSingleFileUtilTest`).
  - **Repository (`./gradlew repositoryTest`, `@Tag("repository")`):** `@DataJpaTest` against real PostgreSQL 16 (`pgvector/pgvector:pg16`) via Testcontainers.
  - **WebMvc Slice (`./gradlew webMvcTest`, `@Tag("webmvc")`):** `@WebMvcTest` with real `SecurityConfig`, `JwtAuthenticationFilter`, `IpRateLimitingFilter`, and `GlobalExceptionHandler`.
  - **Integration (`./gradlew integrationTest`, `@Tag("integration")`):** `@SpringBootTest` + `MockMvc` + Testcontainers (`pgvector/pgvector:pg16` + `redis:7-alpine`). Only external Gemini HTTP `EmbeddingModel` is replaced by a deterministic 768-dim stub.
  - **Defect Tracking (`./gradlew defectTest`, `@Tag("known-defect")`):** Confirmed failing defect tests are reproduced, fixed, confirmed, and promoted into the permanent regression suite (`./gradlew test`).
- **Entry / Exit Criteria:** Clean compilation (`./gradlew compileJava compileTestJava`), 100% pass rate on `./gradlew test`, all validated `known-defect` tests fixed and regression-verified, real JaCoCo initial/final reports archived, and all pending gaps explicitly disclosed.
- **Test Portability:** `src/test/resources/tika-config.xml` excludes host-dependent `TesseractOCRParser` during automated runs; `testcontainers.version=1.21.4` ensures Docker Engine 29+ compatibility.

---

## 2. System Architecture

RAG Hub follows a four-tier layered Spring Boot architecture (see [architecture-diagram.png](../architecture-diagram.png)):
1. **Security & Traffic Control:** `IpRateLimitingFilter` (Bucket4j, 10 req/min) → `JwtAuthenticationFilter` (`HttpOnly` cookie JWT) → `SecurityConfig` (stateless auth, CORS) → `GlobalExceptionHandler` (structured JSON errors).
2. **REST API Layer:** `AuthController` (`/api/v1/auth`), `UserController` (`/api/v1/users`), `DocumentController` (`/api/v1/documents`), `ConversationController` (`/api/v1/conversations`).
3. **Business Logic & Utilities:** `authService`, `JwtService`, `CookieUtils`, `EmailService`, `UserService`, `DocumentService`, `ProcessSingleFileUtil`, `ConversationService`, `ChatService` (Resilience4j + SSE), `TokenUsageLimitQuota`, `SaveToCacheUtil`, `RedisUtil`.
4. **Data Stores & External Services:** PostgreSQL 16 (relational tables), PgVector (`vector_store` table for document & cache embeddings), Redis 7 (refresh/reset tokens, 10-message sliding chat history, rate limits, monthly token quotas), Gemini API, SMTP Mail.

---

## 3. Numbered Functional Requirements (Req 1–25)

| Req | Module | Specification Summary | Current Test Status |
|---:|---|---|---|
| **1** | Auth | Register with unique email, unique username (3–50), strong matching password (>=8, upper/lower/digit/special) | Unit & Validation covered (D6 fixed) |
| **2** | Auth | Login returns `HttpOnly`, `Secure`, `SameSite=Strict` access/refresh JWT cookies; refresh stored in Redis | Unit covered |
| **3** | Auth | Refresh rotates token pair and replaces stored refresh token in Redis | Unit covered (D2 fixed) |
| **4** | Auth | Logout revokes Redis refresh token and clears authentication cookies | Unit covered (D1 fixed) |
| **5** | Auth | Forgot/reset password via 15-min Redis token invalidates reset & active refresh tokens | Unit + Integration (mocked SMTP) covered |
| **6** | User | View own profile (ID, username, email, createdAt) | Unit covered |
| **7** | User | Update email/username; reject duplicates (`409`) or blanks (`400`) | Unit & Validation covered |
| **8** | User | Change password with current + matching new password; invalidates refresh token | Unit & Validation covered |
| **9** | User | Delete account cascading to documents, vector embeddings, conversations/messages, sessions | Unit + Repo cascade covered (D1 fixed) |
| **10** | Docs | Upload 1–5 `.pdf`/`.txt`/`.docx` files (<=10 MB); reject unsupported, empty, or oversized uploads | Unit covered (D3 & D4 fixed) |
| **11** | Docs | Async Apache Tika parse, token chunking, metadata tagging, PgVector storage; reject unextractable text (`422`) | Unit + Real Tika covered (D4 & D5 fixed) |
| **12** | Docs | Uploading new documents automatically invalidates user's cached RAG answers | Unit covered |
| **13** | Docs | Paginated document list & owned single-document details (block other users with `404`) | Unit covered |
| **14** | Docs | Delete owned document removing DB record and PgVector embeddings | Unit covered |
| **15** | Conv | Create titled conversations, paginated list, view owned conversation (cross-user isolated) | **Full 4-layer coverage** |
| **16** | Conv | Delete owned conversation removing DB messages, Redis chat history, and PgVector cache | **Full 4-layer coverage** |
| **17** | Conv | Cursor-based message pagination with limit `1..100` | **Full 4-layer coverage** |
| **18** | Conv | Delete owned `USER` message (cascade `ASSISTANT` + Redis + PgVector); forbid `ASSISTANT` delete (`403`) | **Full 4-layer coverage** |
| **19** | RAG | Send prompt (1–500 chars) in owned conversation; stream SSE (`sources` then `delta`) | **Unit + Validation covered** (`ChatRequestValidationTest`, `ChatServiceTest`) |
| **20** | RAG | Check PgVector semantic cache (threshold `0.93`) before LLM without consuming quota | **Unit covered** (`ChatServiceTest`, `SaveToCacheUtilTest`) |
| **21** | RAG | Cache miss retrieves top-4 chunks + last 10 Redis messages, streams LLM, saves Q&A/Redis/cache | **Unit + Embedded HTTP SSE covered** (`ChatServiceTest`) |
| **22** | RAG | Manually clear user's cached RAG answers | **Unit + Integration covered** (`ChatServiceTest`, `RateLimitingAndErrorHandlingIntegrationTest`) |
| **23** | Quota | Monthly Redis token quota (`1,000,000` tokens, 30-day TTL); reject once reached | **Unit (`StepVerifier`) covered** (`TokenUsageLimitQuotaTest`, `ChatServiceTest`) |
| **24** | Limits | Per-IP Bucket4j (`10/min`) and Resilience4j LLM (`5/60s`) returning `429` | **Unit + Integration covered** (`IpRateLimitingFilterTest`, `RateLimitingAndErrorHandlingIntegrationTest`) |
| **25** | Security | JWT auth on all non-public routes; structured JSON error responses | **Unit + WebMvc + Integration covered** (`JwtAuthenticationFilterTest`, `GlobalExceptionHandlerTest`, `ConversationControllerWebMvcTest`, Integration) |

---

## 4. Risk Register

| ID | Category | Risk Description | Likelihood | Impact | Mitigation | Status |
|---|---|---|---|---|---|---|
| **R-01** | Security | Cross-user IDOR access to conversations, messages, or documents | Medium | High | Enforce `userId` predicates in JPQL & test with two-user fixtures across all layers | Mitigated (M3–M4) |
| **R-02** | Security | Auth cookies survive logout due to `Path=/` mismatch (D1) | High | High | Match clear cookie paths to creation paths & enforce via regression test | **Closed** |
| **R-03** | Data Integrity | Orphan PgVector vectors on mixed-batch upload failure (D4) or rolled-back delete | Medium | High | Pre-validate upload batches upfront; run delete cleanup in `afterCommit()` | **Mitigated** |
| **R-04** | Functionality | `TokenTextSplitter` emitting unsplit documents due to `maxNumChunks=0` (D5) | High | High | Configure builder explicitly & assert multi-chunk splitting | **Closed** |
| **R-05** | Reliability | Timestamp-only cursor pagination dropping co-timestamped boundary rows (D10) | Medium | Medium | Deterministic test timestamps; logged D10 for `(createdAt DESC, id DESC)` tie-breaker | **Open** |
| **R-06** | Portability | Host Tesseract without `eng` tessdata breaking Tika blank-PDF tests (ENV-1) | Medium | Medium | Test-only `tika-config.xml` excluding `TesseractOCRParser` | **Mitigated** |
| **R-07** | Infrastructure | Docker Engine 29+ rejecting Testcontainers 1.19.x API v1.32 | High | Medium | Pinned `testcontainers.version = "1.21.4"` in `build.gradle` | **Closed** |
| **R-08** | Scope / Schedule | Teammate reflections, performance evidence, static analysis, and remote CI evidence | Medium | Medium | All 3 individual reflections, performance evidence, and static analysis are completed; refresh archived regression log/JaCoCo CSV & CI link for post-PR #5/#6 `main` | **Mitigated** |

---

## 5. Code & Test Review Findings

- **Fixed Production Defects (D1–D6):** See [defects-and-regression.md](defects-and-regression.md) for full lifecycle details (`CookieUtils`, `JwtService`, `DocumentService`, `ProcessSingleFileUtil`, and password DTOs).
- **Open Production Findings (D7–D17):** `Conversation.getUserId()` infinite recursion (`D7`), wrong Lettuce `@Param` import in repositories (`D8`), `getMessagesForConversation` returning `200 []` instead of `404` for unowned/missing conversations (`D9`), timestamp-only cursor without tie-breaker (`D10`), unused `ChatMessageRepository#findMessages(LocalDateTime)` (`D11`), unused `idsToDelete` & `System.out.println` catch in `ConversationService#deleteMessage` (`D12`), `MethodArgumentTypeMismatchException` mapped to `404` instead of `400` (`D13`), and duplicate `springdoc-openapi-starter-webmvc-ui` dependency in `build.gradle:31,45`. Static analysis (§6) independently **confirmed D7 and D12** and added two new low-severity findings (**D14**, **D15**).
- **Test Suite Review Findings:**
  - *Resolved:* Tagged `ConversationServiceTest` (`unit`), added `repository`/`webmvc`/`integration` tags and Gradle tasks, fixed JaCoCo to aggregate all `*.exec` files, and cleaned merge residue/duplicates in `JwtAuthenticationFilterTest`.
  - *Open:* `AuthControllerTest`, `UserControllerTest`, and `DocumentControllerTest` are plain Mockito unit tests rather than `@WebMvcTest` slice tests; `EmailService` still lacks a dedicated unit test (though it is exercised via mocked `JavaMailSender` in `RagPgVectorAndMockedApisIntegrationTest`).

---

## 6. Static Analysis Output

### Real Compiler Diagnostics (`./gradlew compileJava`)
```text
Note: src/main/java/dev/totos/rag_hub/config/RateLimiterConfig.java uses or overrides a deprecated API.
Note: src/main/java/dev/totos/rag_hub/config/GeminiEmbeddingConfig.java uses unchecked or unsafe operations.
```
- `RateLimiterConfig.java`: Bucket4j Lettuce builder deprecation under `8.10.1`.
- `GeminiEmbeddingConfig.java:74`: Unchecked cast `(List<Double>) embeddingMap.get("values")`.

### Dedicated Static Analysis Tools: Checkstyle, PMD, SpotBugs (own execution, commit `2f86125`)

**How to run:** `./gradlew staticAnalysis` runs three tools on `src/main` and writes reports to `build/reports/{checkstyle,pmd,spotbugs}/`.
The findings are reported, not enforced (`ignoreFailures = true`), so they never break the test jobs in CI.

| Tool | Version | What it checks | Configuration | Raw output |
|---|---|---|---|---|
| **Checkstyle** | 14.5.0 | Source rules: unused/star imports, empty catch, `equals`/`hashCode`, naming conventions | [config/checkstyle/checkstyle.xml](../config/checkstyle/checkstyle.xml) (curated, formatting rules left out) | [XML](evidence/static-analysis/checkstyle-main.xml) · [HTML](evidence/static-analysis/checkstyle-main.html) |
| **PMD** | 7.30.0 | Source rules: best practices, error-prone, design, code style | [config/pmd/ruleset.xml](../config/pmd/ruleset.xml) (PMD `quickstart`) | [XML](evidence/static-analysis/pmd-main.xml) · [HTML](evidence/static-analysis/pmd-main.html) |
| **SpotBugs** | 4.10.5 (Gradle plugin 6.5.15) | Bytecode bug patterns: correctness, bad practice, exposure, null-safety | effort `MAX`, confidence ≥ `MEDIUM` | [XML](evidence/static-analysis/spotbugs-main.xml) · [HTML](evidence/static-analysis/spotbugs-main.html) |

#### Results summary
| Tool | Findings | Breakdown |
|---|---:|---|
| Checkstyle | **67** warnings in 29 files | `UnusedImports` 40, `AvoidStarImport` 11, `RedundantImport` 4, `MethodName` 4, `TypeName` 2, `ConstantName` 2, `HiddenField` 1, `OneStatementPerLine` 1, `MemberName` 1, `ParameterName` 1 |
| PMD | **69** violations | `UnnecessaryImport` 44, `GuardLogStatement` 5, `MethodNamingConventions` 4, `UncommentedEmptyConstructor` 4, `VariableCanBeInlined` 3, `ClassNamingConventions` 2, `UselessParentheses` 2, `UnusedLocalVariable` 1, `UnnecessarySemicolon` 1, `FormalParameterNamingConventions` 1, `UseLocaleWithCaseConversions` 1, `UseCollectionIsEmpty` 1 |
| SpotBugs | **35** bugs (1 high, 34 medium priority) | `EI_EXPOSE_REP2` 17, `EI_EXPOSE_REP` 5, `NM_METHOD_NAMING_CONVENTION` 4, `NM_CLASS_NAMING_CONVENTION` 2, `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE` 2, `IL_INFINITE_RECURSIVE_LOOP` 1, `UC_USELESS_OBJECT` 1, `DLS_DEAD_LOCAL_STORE` 1, `RV_RETURN_VALUE_IGNORED_BAD_PRACTICE` 1, `VA_FORMAT_STRING_USES_NEWLINE` 1 |

#### Triage of the findings that matter
| Finding | Tool(s) | Location | Triage |
|---|---|---|---|
| **Infinite recursive loop** (`IL_INFINITE_RECURSIVE_LOOP`, high priority) | SpotBugs | `entity/Conversation.java:78` | **Confirms D7**, found independently of the manual review. `getUserId()` calls itself and throws `StackOverflowError` when invoked. |
| Useless object `idsToDelete` (`UC_USELESS_OBJECT`) | SpotBugs | `service/ConversationService.java:148` | **Confirms D12** (unused list). |
| Dead local `response` map (`DLS_DEAD_LOCAL_STORE`, `UnusedLocalVariable`) | SpotBugs + PMD | `controllers/DocumentController.java:116` | **New → D14** (Low). Leftover code: the response body is built and then discarded (`204` has no body). |
| Ignored `File.delete()` result (`RV_RETURN_VALUE_IGNORED_BAD_PRACTICE`) | SpotBugs | `utils/ProcessSingleFileUtil.java:60` | **New → D15** (Low). If deleting the uploaded temp file fails, nothing is logged, so temp files can pile up unnoticed. |
| Java naming violations: class `authService`, record `cursorPageResponse`, methods `Login`/`FindMe`/`DeleteMe`/`UploadDocument`, field/parameter `ProcessSingleFileUtil` | Checkstyle + PMD + SpotBugs | `service/authService.java`, `records/cursorPageResponse.java`, controllers, `service/DocumentService.java:28,36` | Maintainability. All three tools agree. A rename is a safe refactor but touches tests, so it is left for a separate change. |
| `toLowerCase()` without `Locale` | PMD | `service/DocumentService.java:72` | Low. The file extension check depends on the default locale (e.g. Turkish dotless `ı`). No supported extension contains `I`, so there is no current impact; `Locale.ROOT` would make it explicit. |
| Possible null from `similaritySearch(...)` | SpotBugs | `service/ChatService.java:116,178` | Low. `VectorStore` implementations return an empty list, not `null`. Noted as defensive-coding advice. |
| `EI_EXPOSE_REP` / `EI_EXPOSE_REP2` (22) | SpotBugs | Spring beans (constructor-injected), JPA entities, records with `List` fields | **False positives in this context.** Spring-managed singletons and JPA entities deliberately share references; these patterns are expected. |
| Unused / redundant / star imports (Checkstyle 55, PMD 44) | Checkstyle + PMD | 29 files | Cosmetic. They overlap between the two tools; they can be cleaned up automatically by the IDE. |
