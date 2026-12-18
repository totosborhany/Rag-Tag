# RAG Hub — Black-Box Test Specification

**System Under Test (SUT):** RAG Hub Spring Boot REST & SSE API (`/api/v1/**`)  
**Testing Approach:** Pure External Black-Box Testing via HTTP/SSE (`pytest` + `httpx`)  
**Techniques Applied:**
1. **Equivalence Partitioning (EP) & Boundary Value Analysis (BVA)**
2. **State Transition Testing**

---

## 1. Equivalence Partitioning (EP) & Boundary Value Analysis (BVA)

### 1.1 Authentication (`/api/v1/auth/**`)

| Test ID | Endpoint | Parameter / Condition | Partition / Boundary | Input Sample | Expected HTTP Status |
| :--- | :--- | :--- | :--- | :--- | :---: |
| `AUTH-BVA-01` | `POST /auth/register` | Password length (min = 8) | Valid Lower Boundary (`len = 8`) | `Abcdef1!` | `201` |
| `AUTH-EP-01` | `POST /auth/register` | Strong password | Valid Partition | `StrongP@ssw0rd_99` | `201` |
| `AUTH-BVA-02` | `POST /auth/register` | Password length (min = 8) | Invalid Below Min (`len = 7`) | `Abcde1!` | `400` |
| `AUTH-EP-02` | `POST /auth/register` | Password missing digit | Invalid Partition | `Abcdefg!` | `400` |
| `AUTH-EP-03` | `POST /auth/register` | Password missing uppercase | Invalid Partition | `abcdef1!` | `400` |
| `AUTH-EP-04` | `POST /auth/register` | Password missing lowercase | Invalid Partition | `ABCDEF1!` | `400` |
| `AUTH-EP-05` | `POST /auth/register` | Password missing special char | Invalid Partition | `Abcdef12` | `400` |
| `AUTH-EP-06` | `POST /auth/register` | Blank password / email / username | Invalid Partition | `""` or `"   "` | `400` |
| `AUTH-EP-07` | `POST /auth/register` | `password != confirmPassword` | Invalid Partition | `ValidPass1!` / `ValidPass2!` | `400` |
| `AUTH-EP-08` | `POST /auth/register` | Duplicate email or username | Conflict Partition | Existing email / username | `409` |
| `AUTH-EP-09` | `POST /auth/register` | Malformed JSON body | Invalid Syntax Partition | `{not-valid-json` | `400` |
| `AUTH-EP-10` | `POST /auth/login` | Valid credentials | Valid Partition | Registered email + password | `200` |
| `AUTH-EP-11` | `POST /auth/login` | Wrong password / unknown email | Invalid Credentials Partition | Wrong password or unknown email | `401` |
| `AUTH-EP-12` | `POST /auth/login` | Blank email or password | Invalid Partition | `""` or `"   "` | `400` |
| `AUTH-EP-13` | `POST /auth/forgot-password` | Missing / blank / unknown email | Invalid Partition | `{}`, `""`, unknown email | `400` |
| `AUTH-EP-14` | `POST /auth/reset-password` | Invalid token + valid password | Invalid Token Partition | `token=invalid-reset-token` | `401` |
| `AUTH-BVA-03` | `POST /auth/reset-password` | Weak `newPassword` (`len = 7`) | Invalid Below Min | `Short1!` | `400` |
| `AUTH-EP-15` | `POST /auth/reset-password` | Missing `token` query param | Invalid Missing Param | No `token` param | `400` |
| `AUTH-EP-16` | `POST /auth/register` | `null` required fields | Invalid Null Partition | `email=null` / `username=null` | `400` |
| `AUTH-EP-17` | `POST /auth/logout` | Unauthenticated logout | Unauthenticated Partition | No cookies | `200` / `401` |

### 1.2 User Profile & Password (`/api/v1/users/**`)

| Test ID | Endpoint | Parameter / Condition | Partition / Boundary | Input Sample | Expected HTTP Status |
| :--- | :--- | :--- | :--- | :--- | :---: |
| `USR-EP-01` | `PUT /users/me` | Update `email` only / `username` only / both | Valid Partitions | Unique email and/or username | `200` |
| `USR-EP-02` | `PUT /users/me` | Both `email` and `username` null or blank | Invalid Empty Update | `null`, `""`, `"   "` | `400` |
| `USR-EP-03` | `PUT /users/me` | Duplicate email or username | Conflict Partition | Another user's email / username | `409` |
| `USR-EP-06` | `PUT /users/me` | Idempotent update (same email & username) | Valid Same-Value Partition | User's own current values | `200` |
| `USR-BVA-01` | `PUT /users/me/password` | `newPassword` length (min = 8) | Valid Lower Boundary (`len = 8`) | `NewPass1!` | `200` |
| `USR-BVA-02` | `PUT /users/me/password` | `newPassword` length (min = 8) | Invalid Below Min (`len = 7`) | `NewPa1!` | `400` |
| `USR-EP-04` | `PUT /users/me/password` | Wrong `oldPassword` | Invalid Old Password | `WrongOld1!` | `400` |
| `USR-EP-05` | `PUT /users/me/password` | `newPassword != confirmNewPassword` | Invalid Mismatch | `NewPass1!` / `OtherPass1!` | `400` |

### 1.3 Document Ingestion & Retrieval (`/api/v1/documents/**`)

| Test ID | Endpoint | Parameter / Condition | Partition / Boundary | Input Sample | Expected HTTP Status |
| :--- | :--- | :--- | :--- | :--- | :---: |
| `DOC-BVA-00` | `POST /documents` | File count `0` (missing `file` part) | Invalid Below Min (`0`) | Missing `file` part | `400` |
| `DOC-BVA-01` | `POST /documents` | File count (`MAX_FILE_COUNT = 5`) | Valid Min (`1`) & Max (`5`) | 1 file / 5 `.txt` files | `201` |
| `DOC-BVA-02` | `POST /documents` | File count (`MAX_FILE_COUNT = 5`) | Invalid Above Max (`6`) | 6 `.txt` files | `400` |
| `DOC-EP-01` | `POST /documents` | Supported extensions (case-insensitive) | Valid Partitions | `.txt`, `.TXT`, `.pdf`, `.docx` | `201` |
| `DOC-EP-02` | `POST /documents` | Unsupported / corrupt formats | Invalid Partitions | `.exe`, `.png`, no ext, corrupt `.pdf` | `400` / `422` |
| `DOC-BVA-03` | `POST /documents` | File size (`max-file-size = 10MB`) | Invalid Above Max (`>10MB`) | `10MB + 1KB` `.txt` | `413` |
| `DOC-BVA-04` | `POST /documents` | `0`-byte or whitespace-only file | Invalid Unprocessable Content | `b""`, `"   \n\t "` `.txt` | `400` / `422` |
| `DOC-EP-03` | `GET /documents` | Multi-page `page` & `size` pagination | Valid & Negative/Zero BVA | `(0,2)`, `(1,2)`, `(-1,10)`, `(0,0)` | `200` / `400` |
| `DOC-EP-04` | `GET` / `DELETE /documents/{id}` | Non-existent or malformed UUID | Invalid Resource Partition | `not-a-uuid`, random UUID | `404` |

### 1.4 Conversations, Chat SSE & Rate Limiting (`/api/v1/conversations/**`, Filter)

| Test ID | Endpoint | Parameter / Condition | Partition / Boundary | Input Sample | Expected HTTP Status |
| :--- | :--- | :--- | :--- | :--- | :---: |
| `CONV-EP-01` | `POST /conversations` | `title` valid vs blank/null | Valid vs Invalid Partition | `"Q&A"`, `"A"` vs `""`, `null` | `201` / `400` |
| `CONV-EP-02` | `GET /conversations` | Multi-page offset pagination | Valid Boundaries | 3 items, `size=2` (`page=0,1,2`) | `200` |
| `CONV-BVA-01` | `POST /conversations/{id}/messages` | `message` length (`1..500`) | Valid Exact Min (`1`) & Max (`500`) | `"?"`, exact 500-char prompt | `200` (SSE) |
| `CONV-BVA-02` | `POST /conversations/{id}/messages` | `message` length (`max = 500`) | Invalid Blank & Above Max (`501`) | `""`, `"   "`, `"x" * 501` | `400` |
| `CONV-EP-03` | `POST /conversations/{id}/messages` | Missing conversation UUID | Invalid Resource Partition | Random UUID | `404` |
| `CONV-BVA-03` | `GET /conversations/{id}/messages` | Empty & multi-page cursor (`nextCursor`) | Valid Boundaries | `limit=1` empty; `limit=2` across 4 msgs | `200` (`hasNext`) |
| `CONV-BVA-04` | `GET /conversations/{id}/messages` | Invalid `limit` (`0`, `-1`) | Invalid Below Min | `limit=0`, `limit=-1` | `400` |
| `RATE-BVA-01` | Any endpoint (`IpRateLimitingFilter`) | IP Bucket (`capacity = 10/min`) | Valid Requests `1..10` | 10 calls from 1 IP | `200` (`Remaining: 9..0`) |
| `RATE-BVA-02` | Any endpoint (`IpRateLimitingFilter`) | IP Bucket (`capacity = 10/min`) | Exceeded (`11th` call) | 11th call from same IP | `429` (`Retry-After` header) |
| `RATE-BVA-03` | `POST /conversations/{id}/messages` | `ragLlmLimiter` (`5 req / 60s`) | Valid `1..5` & Exceeded `6th` | 6 chat calls across rotating IPs | `200` (`1..5`), `429` (`6th`) |

---

## 2. State Transition Testing

### 2.1 Authentication & User Account State Machine

```mermaid
stateDiagram-v2
    [*] --> Unauthenticated
    Unauthenticated --> Authenticated : POST /register (201) or POST /login (200)
    Authenticated --> TokenRotated : POST /refresh (200, atomic rotation)
    TokenRotated --> Unauthenticated : Replay old refreshToken (401)
    TokenRotated --> Unauthenticated : POST /logout (200, Max-Age=0)
    Authenticated --> PasswordUpdated : PUT /users/me/password (200)
    PasswordUpdated --> Authenticated : POST /login with new pw (200)
    Authenticated --> Deleted : DELETE /users/me (204, wipes user & cookies)
```

### 2.2 Document & Multi-User Isolation State Machine

```mermaid
stateDiagram-v2
    [*] --> EmptyLibrary
    EmptyLibrary --> Ingested : POST /documents (201, status=COMPLETED)
    Ingested --> Ingested : User B GET/DELETE docId (404 isolation)
    Ingested --> Deleted : User A DELETE /documents/{id} (204)
    Deleted --> Deleted : GET /documents/{id} (404)
```

### 2.3 Conversation, RAG SSE & Message Deletion State Machine

```mermaid
stateDiagram-v2
    [*] --> Created
    Created --> ErrorNoDocs : POST /messages with 0 docs (404)
    Created --> StreamedSSE : Docs uploaded + POST /messages (200 SSE sources+delta)
    StreamedSSE --> CachedHit : Repeat prompt -> SSE from vector cache
    CachedHit --> DeletionBlocked : DELETE ASSISTANT msg (403 Forbidden)
    CachedHit --> MessageCascadeDeleted : DELETE USER msg (204, removes pair)
    MessageCascadeDeleted --> CacheCleared : DELETE /conversations/cache (204)
    CacheCleared --> ConversationDeleted : DELETE /conversations/{id} (204)
```

---

## 3. Traceability Summary (`pytest` Test Files)

| Module | Technique | Markers |
| :--- | :--- | :--- |
| `test_auth_ep_bva.py` | EP & BVA | `ep_bva` |
| `test_users_ep_bva.py` | EP & BVA | `ep_bva` |
| `test_documents_ep_bva.py` | EP & BVA | `ep_bva`, `rag` |
| `test_conversations_ep_bva.py` | EP & BVA | `ep_bva`, `rag` |
| `test_rate_limit_bva.py` | BVA | `ep_bva`, `rate_limit` |
| `test_auth_state_transitions.py` | State Transition | `state_transition` |
| `test_documents_state_transitions.py` | State Transition | `state_transition`, `rag` |
| `test_conversations_state_transitions.py` | State Transition | `state_transition`, `rag` |
