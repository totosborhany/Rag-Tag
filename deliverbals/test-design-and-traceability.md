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
| **Chat prompt / Cache / Quota / Rate limits** (Req 19, 20, 23, 24) | Prompt `0, 1, 500, 501`; similarity `0.929 vs 0.93`; quota `999,999 vs 1,000,000`; IP `10 vs 11`; LLM `5 vs 6` | Boundary accept/reject (`400`/`429`) | `ChatRequestValidationTest`, `ConversationControllerWebMvcTest`, `ChatServiceTest`, `TokenUsageLimitQuotaTest`, `RateLimitingAndErrorHandlingIntegrationTest` | **Passed** |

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

All **323** executed tests passed in [evidence/regression-test-run.log](evidence/regression-test-run.log).

| Test ID | Req. | Technique | Test Class (Count) | Inputs / Scenarios | Expected Result | Actual Result | Status |
|---|---|---|---|---|---|---|---|
| **TC-01** | 1, 2, 5 | EP & BVA | `AuthRequestValidationTest` (55) | Username 2–51, password 7–64, char classes incl. `*-.?~`, emails | Valid pass; invalid rejected | 55/55 passed | **PASSED** |
| **TC-02** | 1–5 | White-box | `AuthControllerTest` (19) | Register/login/refresh/logout/forgot/reset, cookies, conflicts | Exact HTTP codes, cookie flags, Redis ops | 19/19 passed | **PASSED** |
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
| **TC-13** | 11 | Real Tika & BVA | `ProcessSingleFileUtilTest` (15) | `.txt`/`.docx`/`.pdf`, metadata tags, ~4,400-token chunking (D5), blank 422, cleanup | Multi-chunk split; metadata tagged; temp file deleted | 15/15 passed | **PASSED** |
| **TC-14** | 15–18 | White-box & BVA | `ConversationServiceTest` (24) | CRUD, ownership 404, limits `-10..500`, `USER` cascade vs `ASSISTANT` 403, rollback | Ownership enforced; `afterCommit` cleanup only on commit | 24/24 passed | **PASSED** |
| **TC-15** | 15–18 | Real SQL (`@DataJpaTest`) | `ConversationAndChatMessageRepositoryTest` (15) | CRUD, User A/B isolation, cascades, 5 `NOT NULL` tests, 7-msg DESC cursor traversal | Zero duplicates/gaps; strict PostgreSQL constraints | 15/15 passed | **PASSED** |
| **TC-16** | 15–18, 25 | `@WebMvcTest` | `ConversationControllerWebMvcTest` (19) | 401 unauth (6 routes), 400 validation, limits 0/1/5/100/101, 403/404 | Exact HTTP codes, JSON schemas, cookie auth | 19/19 passed | **PASSED** |
| **TC-17** | 15–18, 25 | `@SpringBootTest` E2E | `ConversationManagementIntegrationTest` (7) + `RagHubApplicationTests` (1) | User A/B isolation, 7-msg pagination, DELETE conv/USER/ASSISTANT + rollback across PostgreSQL, PgVector & Redis | All 3 real stores verified; rollback leaves stores intact | 8/8 passed | **PASSED** |
| **TC-18** | 19–24 | Reactive / Limits / BVA | `ChatServiceTest`, `TokenUsageLimitQuotaTest`, `SaveToCacheUtilTest`, `ChatRequestValidationTest`, `IpRateLimitingFilterTest`, `GlobalExceptionHandlerTest`, `GeminiEmbeddingModelTest`, `ConversationControllerWebMvcTest$ChatAndCacheEndpoints` (11), `RateLimitingAndErrorHandlingIntegrationTest` (4) | SSE `sources`→`delta`, cache hit/miss, quota `999,999/1,000,000`, prompt `0/1/500/501`, IP `10/11`, LLM `5/6`, `DELETE /cache` | Boundary accept/reject, `429`, ordered SSE | All passed; async completion dispatch fails (D14, `known-defect`) | **PASSED** (D14 open) |

---

## 5. Requirements-to-Test Traceability Matrix

| Req. | Unit | Repository | WebMvc | Integration | Linked Defects | Coverage Status |
|---|---|---|---|---|---|---|
| **Req 1** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest` | — | PENDING | PENDING | D6 (Closed) | Covered (Unit) |
| **Req 2** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | PENDING | — | Covered (Unit) |
| **Req 3** | `AuthControllerTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | PENDING | D2 (Closed) | Covered (Unit) |
| **Req 4** | `AuthControllerTest`, `JwtServiceTest`, `CookieUtilsTest`, `RedisUtilTest` | — | PENDING | PENDING | D1 (Closed) | Covered (Unit) |
| **Req 5** | `AuthRequestValidationTest`, `AuthControllerTest`, `AuthServiceTest`, `RedisUtilTest`, `EmailServiceTest` | — | PENDING | PENDING | — | Covered (Unit) |
| **Req 6–8** | `UserControllerTest`, `UserServiceTest`, `UserRequestValidationTest` | — | PENDING | PENDING | — | Covered (Unit) |
| **Req 9** | `UserControllerTest`, `UserServiceTest`, `CookieUtilsTest` | `ConversationAndChatMessageRepositoryTest` (User cascade) | PENDING | PENDING | D1 (Closed) | Covered (Unit + Repo) |
| **Req 10–14** | `DocumentControllerTest`, `DocumentServiceTest`, `ProcessSingleFileUtilTest` (Real Tika) | — | PENDING | PENDING | D3, D4, D5 (Closed); ENV-1 | Covered (Unit + Real Tika) |
| **Req 15–18** | `ConversationServiceTest` | `ConversationAndChatMessageRepositoryTest` | `ConversationControllerWebMvcTest` | `ConversationManagementIntegrationTest` | D7–D13 (Open) | **Covered (All 4 Layers)** |
| **Req 19–24** | `ChatServiceTest`, `ChatRequestValidationTest`, `TokenUsageLimitQuotaTest`, `SaveToCacheUtilTest`, `IpRateLimitingFilterTest`, `GeminiEmbeddingModelTest` | — | `ConversationControllerWebMvcTest$ChatAndCacheEndpoints` | `RateLimitingAndErrorHandlingIntegrationTest` | D14 (Open) | **Covered (Unit + WebMvc + Integration)** |
| **Req 25** | `JwtAuthenticationFilterTest` | — | `ConversationControllerWebMvcTest` | `ConversationManagementIntegrationTest`, `RagHubApplicationTests` | D13 (Open) | Partial (Filter + M4) |
