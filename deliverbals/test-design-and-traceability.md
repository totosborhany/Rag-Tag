# Test Design & Requirements Traceability

---

## 1. Equivalence Partitioning (EP) & Boundary Value Analysis (BVA)

| Feature (Req.) | Tested Boundaries / Partitions | Expected Behavior | Test Class(es) | Status |
|---|---|---|---|---|
| **Username length** (Req 1, 7) | `null`, `""`, `"   "`, len `2`, **`3`**, `4`, `49`, **`50`**, `51` | `3..50` non-blank valid; `<=2`, `>=51`, blank rejected | `AuthRequestValidationTest`, `UserRequestValidationTest` | **Passed** |
| **Password rules** (Req 1, 5, 8) | len `7`, **`8`**, `9`, `64`; missing upper/lower/digit/special; special chars `@#$%^&+=!_` and `*-.?~` | `>=8` with all 4 classes valid (incl. extended special chars, D6); others rejected | `AuthRequestValidationTest`, `UserRequestValidationTest` | **Passed** |
| **Upload file count** (Req 10) | `null`, `0`, **`1`**, `2`, `4`, **`5`**, `6`, `10` | `1..5` -> `201`; `null`, `0`, `>=6` -> `400` | `DocumentControllerTest` | **Passed** |
| **Upload file type & size** (Req 10, 11) | Valid `.pdf`/`.txt`/`.docx` (case-insensitive) vs mismatched ext/MIME (`.exe`, `.png`, `.doc`, `.zip`, `octet-stream`, no ext), `0`-byte file (D3), blank txt/pdf (`422`), `>10 MB` (`413`) | Only non-empty supported ext+MIME with extractable text accepted | `DocumentServiceTest`, `ProcessSingleFileUtilTest` | **Passed** |
| **Cursor pagination `limit`** (Req 17) | `-10`, `-1`, `0`, **`1`**, `5` (default), **`100`**, `101`, `500` | `1..100` -> `200` (fetches `limit+1` for `hasNext`); `<1` or `>100` -> `400` | `ConversationServiceTest`, `ConversationControllerWebMvcTest`, `ConversationManagementIntegrationTest` | **Passed** |
| **Chat prompt length** (Req 19) | `null`, `""`, `"   "`, len **`1`**, `2`, `499`, **`500`**, `501`, `600` | `1..500` non-blank valid; blank or `>500` rejected | `ChatRequestValidationTest` | **Passed** |
| **Semantic cache & quota** (Req 20, 23) | Similarity threshold `0.93`; quota `0`, `500,000`, `999,999`, **`1,000,000`**, `1,000,001`; absent key | Cache hit skips quota; `<1,000,000` allowed, `>=1,000,000` rejected (`400`) | `ChatServiceTest`, `TokenUsageLimitQuotaTest` | **Passed** |
| **Rate limiters** (Req 24) | Bucket4j IP: 1st–10th (`remaining 9..0`) vs 11th (`429`); Resilience4j LLM: 1st–5th vs 6th (`429`) | Exact limit allowed; next request returns `429` with retry header; other IPs isolated | `IpRateLimitingFilterTest`, `RateLimitingAndErrorHandlingIntegrationTest` | **Passed** |

---

## 2. Decision Tables

### A. Message Deletion (`ConversationService#deleteMessage` — Req 18)

| Condition / Action | R1 | R2 | R3 | R4 | R5 | R6 |
|---|---|---|---|---|---|---|
| Authenticated | No | Yes | Yes | Yes | Yes | Yes |
| Message exists in conversation & owned by user | - | No | Yes | Yes | Yes | Yes |
| Role | - | - | `ASSISTANT` | `USER` | `USER` | `USER` |
| Paired `ASSISTANT` reply exists (`parentMessageId`) | - | - | - | Yes | No | Yes |
| DB Transaction commits | - | - | - | Yes | Yes | No (Rollback) |
| **HTTP Status** | `401` | `404` | `403` | `204` | `204` | *(Rolled back)* |
| **PostgreSQL Deletion** | None | None | None | `USER` + `ASSISTANT` | `USER` only | Reverted |
| **Redis & PgVector Cleanup (`afterCommit`)** | None | None | None | Both Redis entries + PgVector | User Redis entry + PgVector | None |

### B. Document Batch Upload (`DocumentController` / `DocumentService` — Req 10, 11, 12)

| Condition / Action | R1 | R2 | R3 | R4 | R5 |
|---|---|---|---|---|---|
| File count in `1..5` | No | Yes | Yes | Yes | Yes |
| All files valid ext & MIME | - | No | Yes | Yes | Yes |
| All files non-empty (`size > 0`) | - | - | No | Yes | Yes |
| Extractable text present (Tika) | - | - | - | No | Yes |
| **HTTP Status** | `400` | `400` | `400` | `422` | `201` |
| **Embed / Save DB / Clear Cache** | None | None (D4) | None (D3) | None | Embed chunks (D5) + Save + Clear Cache |

---

## 3. State Transition Models

### A. Refresh Token Lifecycle (`JwtServiceTest$RefreshTokenLifecycle`, `AuthControllerTest` — Req 2, 3, 4, 8, 9)
```mermaid
stateDiagram-v2
    [*] --> NONE
    NONE --> ACTIVE : Login / Register (stored in Redis, 7d TTL)
    ACTIVE --> ROTATED : POST /refresh (new unique jti stored, old invalidated)
    ROTATED --> ACTIVE : New token active
    ACTIVE --> REVOKED : Logout / Password Change / Reset / Account Delete
    ACTIVE --> EXPIRED : 7-day exp / Redis TTL elapsed
    ROTATED --> [*] : Old token replay -> 401
    REVOKED --> [*] : Refresh -> 401
    EXPIRED --> [*] : Refresh -> 401
```

### B. Password Reset Token Lifecycle (`AuthServiceTest$ResetTokenLifecycle` — Req 5)
```mermaid
stateDiagram-v2
    [*] --> ISSUED : POST /forgot-password (UUID token, 15m Redis TTL)
    ISSUED --> ISSUED : Reset with mismatched passwords (400, token kept)
    ISSUED --> CONSUMED : Valid reset (password updated, reset & refresh tokens deleted)
    ISSUED --> EXPIRED : 15m TTL expires
    CONSUMED --> [*] : Replay -> BadCredentialsException
    EXPIRED --> [*] : Reset -> BadCredentialsException
```

---

## 4. Executed Test Cases Summary

All **408** tests in the archived pre-PR #5 run passed in [evidence/regression-test-run.log](evidence/regression-test-run.log). After PR #5 (`cd613ad`) merged, 4 additional integration test classes (12 tests, `TC-25` to `TC-28` below, detailed in [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md)) brought the source suite to **420** JUnit tests across **30** concrete classes. Re-run `./gradlew clean test jacocoTestReport` with Docker to refresh the archived log.

| Test ID | Req. | Technique | Test Class (Count) | Inputs / Scenarios | Expected Result | Actual Result | Status |
|---|---|---|---|---|---|---|---|
| **TC-01** | 1, 2, 5 | EP & BVA | `AuthRequestValidationTest` (55) | Username 2–51, password 7–64, char classes incl. `*-.?~`, emails | Valid pass; invalid rejected | 55/55 passed | **PASSED** |
| **TC-02** | 1–5 | White-box | `AuthControllerTest` (20) | Register/login/refresh/logout/forgot/reset (incl. blank & null new password), cookies, conflicts | Exact HTTP codes, cookie flags, Redis ops | 20/20 passed | **PASSED** |
| **TC-03** | 1, 2, 5 | White-box & State | `AuthServiceTest` (16) | BCrypt hashing, generic 401, reset token ISSUED→CONSUMED/EXPIRED | Salted hash, single-use token, session revoke | 16/16 passed | **PASSED** |
| **TC-04** | 2–4, 25 | White-box & State | `JwtServiceTest` (21) | Round-trip, expiry, tamper, secret isolation, same-second rotation (`jti`) | Invalid/reused rejected; unique `jti` on rotate | 21/21 passed | **PASSED** |
| **TC-05** | 2–4, 9 | White-box | `CookieUtilsTest` (8) | Access/refresh create & clear cookies | `HttpOnly/Secure/SameSite=Strict`; matching clear paths | 8/8 passed | **PASSED** |
| **TC-06** | 2–5 | White-box | `RedisUtilTest` (10) | Refresh (7d) & reset (15m) save/get/delete | Exact key prefixes & TTLs | 10/10 passed | **PASSED** |
| **TC-07** | 25 | Branch | `JwtAuthenticationFilterTest` (21) | Valid/invalid/missing cookies, 10 public & 4 protected routes, 401 JSON | Public skipped; valid sets principal; expired→401 | 21/21 passed | **PASSED** |
| **TC-08** | 6–9 | White-box | `UserControllerTest` (8) | GET/PUT/DELETE `/users/me`, PUT `/password` | No hash leak; cookies cleared only on delete success | 8/8 passed | **PASSED** |
| **TC-09** | 6–9 | White-box | `UserServiceTest` (23) | Profile view/update/conflicts/blanks, password change, cascade delete | 409 conflicts, 400 blanks, DB+Doc+Vector+Redis delete | 23/23 passed | **PASSED** |
| **TC-10** | 7, 8 | EP & BVA | `UserRequestValidationTest` (21) | Update username 2/3/50/51, emails; password 7/8 & char classes | Valid bounds pass; invalid rejected | 21/21 passed | **PASSED** |
| **TC-11** | 10, 12–14 | BVA & White-box | `DocumentControllerTest` (15) | File count 0/1/2/4/5/6/10, cache clear order, listing, foreign 404, delete | 1–5→201 + cache clear; 0/6+→400 | 15/15 passed | **PASSED** |
| **TC-12** | 10, 11, 13, 14 | EP & White-box | `DocumentServiceTest` (25) | Ext/MIME, 0-byte file (D3), mixed batch (D4), 422/413, delete cascade | Empty & mixed rejected upfront; vector+DB deleted | 25/25 passed | **PASSED** |
| **TC-13** | 11 | Real Tika & BVA | `ProcessSingleFileUtilTest` (16) | `.txt`/`.docx`/`.pdf`, metadata tags, ~4,400-token chunking (D5), blank 422, cleanup (incl. already-deleted temp file) | Multi-chunk split; metadata tagged; temp file deleted | 16/16 passed | **PASSED** |
| **TC-14** | 15–18 | White-box & BVA | `ConversationServiceTest` (24) | CRUD, ownership 404, limits `-10..500`, `USER` cascade vs `ASSISTANT` 403, rollback | Ownership enforced; `afterCommit` cleanup only on commit | 24/24 passed | **PASSED** |
| **TC-15** | 15–18 | Real SQL (`@DataJpaTest`) | `ConversationAndChatMessageRepositoryTest` (15) | CRUD, User A/B isolation, cascades, 5 `NOT NULL` tests, 7-msg DESC cursor traversal | Zero duplicates/gaps; strict PostgreSQL constraints | 15/15 passed | **PASSED** |
| **TC-16** | 15–18, 25 | `@WebMvcTest` | `ConversationControllerWebMvcTest` (19) | 401 unauth (6 routes), 400 validation, limits 0/1/5/100/101, 403/404 | Exact HTTP codes, JSON schemas, cookie auth | 19/19 passed | **PASSED** |
| **TC-17** | 15–18, 25 | `@SpringBootTest` E2E | `ConversationManagementIntegrationTest` (7) + `RagHubApplicationTests` (1) | User A/B isolation, 7-msg pagination, DELETE conv/USER/ASSISTANT + rollback across PostgreSQL, PgVector & Redis | All 3 real stores verified; rollback leaves stores intact | 8/8 passed | **PASSED** |
| **TC-18** | 19 | EP & BVA | `ChatRequestValidationTest` (11) | Prompt `null`/`""`/blank, lengths `1, 2, 499, 500, 501, 600` | `1..500` non-blank pass; others rejected | 11/11 passed | **PASSED** |
| **TC-19** | 19–22, 24 | Reactor `StepVerifier` + HTTP SSE | `ChatServiceTest` (15) | Cache hit (`0.93`, no quota), miss + SSE streaming + usage + Redis 10-item trim, empty context `404`, upstream `502` SSE error, malformed/empty/`usage:null` LLM chunks, non-API internal error, client cancel (hit & miss), cache clear, `429` fallback | Exact SSE event order & store updates; no internal details leaked; nothing persisted after cancel | 15/15 passed | **PASSED** |
| **TC-20** | 23 | Reactor `StepVerifier` BVA | `TokenUsageLimitQuotaTest` (12) | Usage `0, 500k, 999,999, 1,000,000, 1,000,001`, absent key, 30-day TTL on first write only, delete | Exact quota boundary & TTL behavior | 12/12 passed | **PASSED** |
| **TC-21** | 20, 21 | White-box | `SaveToCacheUtilTest` (4) | Full metadata save, null optional defaults, null `userId`/`id`, VectorStore error handling | Exact metadata keys; exceptions caught | 4/4 passed | **PASSED** |
| **TC-22** | 24, 25 | White-box | `IpRateLimitingFilterTest` (4) + `GlobalExceptionHandlerTest` (9) | Bucket4j allowed/0-remaining/rejected, `RateLimitHandler` `429`, all `GlobalExceptionHandler` branches (`400`/`401`/`403`/`404`/`413`/`422`/`429`/`500`) | Structured JSON & headers on all error paths | 13/13 passed | **PASSED** |
| **TC-23** | 22, 24, 25 | `@SpringBootTest` E2E | `RateLimitingAndErrorHandlingIntegrationTest` (4) | Real Redis Bucket4j 10/min + IP isolation, real Resilience4j 5/60s `429`, real PgVector `/cache` clear, malformed JSON & validation maps | All real limits & handlers enforced end-to-end | 4/4 passed | **PASSED** |
| **TC-24** | 15–19, 22 | White-box & BVA + Reactor `StepVerifier` | `ConversationControllerTest` (24) | CRUD 201/200/204, foreign 404, page metadata, limits 1/5/100 vs 0/101, cursor null vs populated, USER 204 vs ASSISTANT 403, SSE relay order, error event & 429 propagation, client cancel, `/cache` 204, non-UUID principal | Exact status codes; SSE events relayed unchanged; upstream cancelled on disconnect | 24/24 passed | **PASSED** |
| **TC-25** | 1, 6, 9, 13–18 | `@SpringBootTest` + Postgres | `RepositoryIntegrationTest` (3, PR #5) | User unique constraints, Document tenant scoping/pagination/delete, Conversation/Message cursor & cascade (`INT-DB-01..03`) | Unique violations thrown; tenant isolation & cascades enforced | See [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) | **PASSED (PR #5)** |
| **TC-26** | 10, 16, 18 | `@SpringBootTest` + Postgres/Redis/PgVector | `TransactionAndRollbackIntegrationTest` (3, PR #5) | `afterCommit()` skip on rollback & fire on commit for delete conv/message; batch ingest rollback (`INT-TX-01..03`) | Rollback leaves all 3 stores intact; commit cleans all 3 | See [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) | **PASSED (PR #5)** |
| **TC-27** | 2–5, 23, 24 | `@SpringBootTest` + Redis | `RedisAndQuotaIntegrationTest` (3, PR #5) | Refresh/reset token TTLs, 1M token quota boundary & delete, 11-call IP Bucket4j limiter (`INT-RD-01..03`) | Exact TTLs, quota limit, and 429 on 11th request | See [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) | **PASSED (PR #5)** |
| **TC-28** | 5, 11, 14, 19–22 | `@SpringBootTest` + PgVector + `MockWebServer` + mock SMTP | `RagPgVectorAndMockedApisIntegrationTest` (3, PR #5) | Tenant-scoped PgVector ingest/delete, SSE miss/hit cache + quota + history + cache clear, forgot/reset via mocked `JavaMailSender` (`INT-RAG-01..02`, `INT-API-03`) | User-scoped vector cleanup; cache hit skips LLM; reset updates BCrypt hash | See [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) | **PASSED (PR #5)** |

---

## 5. Requirements-to-Test Traceability Matrix

| Req. | Unit | Repository | WebMvc | Integration | System (black-box `pytest`) | Linked Defects | Coverage Status |
|---|---|---|---|---|---|---|---|
| **Req 1** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest` | — | PENDING | `RepositoryIntegrationTest` (User constraints) | `test_auth_ep_bva` | D6 (Closed) | Covered (Unit + Integration + System) |
| **Req 2** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | `RedisAndQuotaIntegrationTest` (refresh TTL) | `test_auth_ep_bva`, `test_auth_state_transitions` | — | Covered (Unit + Integration + System) |
| **Req 3** | `AuthControllerTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | `RedisAndQuotaIntegrationTest` (refresh TTL) | `test_auth_state_transitions` | D2 (Closed) | Covered (Unit + Integration + System) |
| **Req 4** | `AuthControllerTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | `RedisAndQuotaIntegrationTest` (refresh delete) | `test_auth_state_transitions` | D1 (Closed) | Covered (Unit + Integration + System) |
| **Req 5** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest`, `RedisUtilTest` | — | PENDING | `RedisAndQuotaIntegrationTest`, `RagPgVectorAndMockedApisIntegrationTest` (mocked SMTP) | `test_auth_ep_bva` | D16 (Open) | Covered (Unit + Integration + System) |
| **Req 6–8** | `UserControllerTest`, `UserServiceTest`, `UserRequestValidationTest` | — | PENDING | `RepositoryIntegrationTest` (User lookup/constraints) | `test_users_ep_bva` | — | Covered (Unit + Integration + System) |
| **Req 9** | `UserControllerTest`, `UserServiceTest`, `CookieUtilsTest` | `ConversationAndChatMessageRepositoryTest` (User cascade) | PENDING | `RepositoryIntegrationTest` (User cascade) | `test_users_ep_bva`, `test_auth_state_transitions` | D1 (Closed) | Covered (Unit + Repo + Integration + System) |
| **Req 10–14** | `DocumentControllerTest`, `DocumentServiceTest`, `ProcessSingleFileUtilTest` (Real Tika) | — | PENDING | `RepositoryIntegrationTest`, `TransactionAndRollbackIntegrationTest`, `RagPgVectorAndMockedApisIntegrationTest` | `test_documents_ep_bva`, `test_documents_state_transitions` (embedding cases: `rag`) | D3, D4, D5 (Closed); D14, D15, D17 (Open); ENV-1 | Covered (Unit + Real Tika + Integration + System) |
| **Req 15–18** | `ConversationServiceTest`, `ConversationControllerTest` | `ConversationAndChatMessageRepositoryTest` | `ConversationControllerWebMvcTest` | `ConversationManagementIntegrationTest`, `RepositoryIntegrationTest`, `TransactionAndRollbackIntegrationTest` | `test_conversations_ep_bva`, `test_conversations_state_transitions` | D7–D13 (Open) | **Covered (All 4 Layers + System)** |
| **Req 19–21** | `ChatRequestValidationTest`, `ChatServiceTest` (HTTP SSE + `StepVerifier`), `SaveToCacheUtilTest`, `ConversationControllerTest` (SSE endpoint) | — | — | `RagPgVectorAndMockedApisIntegrationTest` (PgVector + `MockWebServer` SSE) | `test_conversations_ep_bva`, `test_conversations_state_transitions` (`rag`) | — | **Covered (Unit + Integration + System)** |
| **Req 22** | `ChatServiceTest`, `ConversationControllerTest` | — | — | `RateLimitingAndErrorHandlingIntegrationTest`, `RagPgVectorAndMockedApisIntegrationTest` (Real PgVector) | `test_conversations_state_transitions` (`rag`) | — | **Covered (Unit + Integration + System)** |
| **Req 23** | `TokenUsageLimitQuotaTest` (`StepVerifier`), `ChatServiceTest` | — | — | `RedisAndQuotaIntegrationTest` (Real Redis) | — | — | **Covered (Unit BVA + Integration)** |
| **Req 24** | `IpRateLimitingFilterTest`, `GlobalExceptionHandlerTest`, `ChatServiceTest` | — | — | `RateLimitingAndErrorHandlingIntegrationTest`, `RedisAndQuotaIntegrationTest` (Real Redis + Resilience4j) | `test_rate_limit_bva` | — | **Covered (Unit + Integration + System)** |
| **Req 25** | `JwtAuthenticationFilterTest`, `GlobalExceptionHandlerTest` | — | `ConversationControllerWebMvcTest` | `ConversationManagementIntegrationTest`, `RateLimitingAndErrorHandlingIntegrationTest`, `RagHubApplicationTests` | `test_auth_ep_bva`, `test_auth_state_transitions` (`401` cases) | D13, D16, D17 (Open) | **Covered (All Layers)** |

**System-level column:** the black-box `pytest` suite in [../blackbox_tests/](../blackbox_tests/) runs over HTTP/SSE against a running server, using EP/BVA and state-transition design ([specification](../blackbox_tests/TEST_SPECIFICATION.md)).
Our run: **78 passed, 4 failed, 16 `rag` tests deselected** (no Gemini key). See the [log](evidence/blackbox/pytest-run.log) and [report](evidence/blackbox/report.html). The failures are triaged in [defects-and-regression.md §4](defects-and-regression.md#4-black-box-system-level-findings) (D9, D16, D17, plus one test-oracle error).
