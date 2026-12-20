# Software Testing Term Project Proposal — RAG Hub

## 1. Team Members

| # | Student Name | Student ID |
| :-: | :--- | :--- |
| 1 | Ahmed Abdelrahman | 320230152 |
| 2 | Amr Mahmoud | 320230204 |
| 3 | Mazen Hatem | 320230207 |

---

## 2. System Description

**RAG Hub** (`dev.totos.rag_hub`) is a backend Retrieval-Augmented Generation (RAG) REST service built with **Java 21** and **Spring Boot 3.3.5**. It allows authenticated users to upload multi-format documents (`.pdf`, `.docx`, `.txt`), automatically parse and split them into token chunks, index their embeddings into a vector database, and ask context-grounded questions through real-time **Server-Sent Events (SSE)** streaming.

The system integrates:
- **Spring AI & Apache Tika** for document text extraction, token-based chunking (`TokenTextSplitter`), embedding generation (`text-embedding-001`), and vector similarity search.
- **PostgreSQL with `pgvector`** for relational persistence (users, documents, conversations, chat messages) and vector storage (document embeddings and semantic answer cache).
- **Redis** for refresh-token session storage, password-reset tokens, sliding conversation history (last 10 messages), IP rate limiting (Bucket4j), and per-user monthly token usage quotas.
- **Spring Security** with stateless dual-JWT authentication stored in `HttpOnly`, `Secure`, `SameSite=Strict` cookies (`accessToken` and `refreshToken`), CORS, and CSRF protection.
- **Resilience4j & Bucket4j** for multi-layered rate limiting on both incoming IP traffic and upstream LLM inference calls.
- **Google Gemini (OpenAI-compatible API) & SMTP Mail** for streaming AI completions and password-reset emails.

---

## 3. System Architecture Diagram

```mermaid
flowchart TB
    Client["Client Application - REST and SSE"]

    subgraph SecurityLayer["Security and Traffic Control Layer"]
        IpFilter["IpRateLimitingFilter - Bucket4j 10 req per min"]
        JwtFilter["JwtAuthenticationFilter - HttpOnly Cookie JWT"]
        SecConfig["SecurityConfig - Stateless Auth, CORS, CSRF"]
        ExHandler["GlobalExceptionHandler - Error Responses"]
    end

    subgraph Controllers["REST API Layer"]
        AuthCtrl["AuthController - /api/v1/auth"]
        UserCtrl["UserController - /api/v1/users"]
        DocCtrl["DocumentController - /api/v1/documents"]
        ConvCtrl["ConversationController - /api/v1/conversations"]
    end

    subgraph Services["Business Logic and Service Layer"]
        AuthSvc["authService"]
        JwtSvc["JwtService and CookieUtils"]
        EmailSvc["EmailService"]
        UserSvc["UserService"]
        DocSvc["DocumentService"]
        FileUtil["ProcessSingleFileUtil - Async Tika and Splitter"]
        ConvSvc["ConversationService"]
        ChatSvc["ChatService - RAG, Resilience4j, SSE"]
        QuotaSvc["TokenUsageLimitQuota"]
        CacheUtil["SaveToCacheUtil - Async Semantic Cache"]
        RedisUtil["RedisUtil"]
    end

    subgraph DataAndExternal["Data Stores and External Services"]
        Postgres[("PostgreSQL - Users, Documents, Conversations, Messages")]
        PgVector[("PgVector Store - Document and Cache Embeddings")]
        RedisStore[("Redis - Tokens, Chat History, Quotas, Rate Limits")]
        GeminiAPI["External LLM and Embedding API - Gemini"]
        Smtp["SMTP Mail Server"]
    end

    Client --> IpFilter
    IpFilter --> JwtFilter
    JwtFilter --> SecConfig
    SecConfig --> AuthCtrl
    SecConfig --> UserCtrl
    SecConfig --> DocCtrl
    SecConfig --> ConvCtrl
    SecConfig -.->|Errors| ExHandler

    AuthCtrl --> AuthSvc
    AuthCtrl --> JwtSvc
    UserCtrl --> UserSvc
    DocCtrl --> DocSvc
    DocCtrl --> ChatSvc
    ConvCtrl --> ConvSvc
    ConvCtrl --> ChatSvc

    AuthSvc --> Postgres
    AuthSvc --> RedisUtil
    AuthSvc --> EmailSvc
    JwtSvc --> RedisUtil
    EmailSvc --> Smtp

    UserSvc --> Postgres
    UserSvc --> PgVector
    UserSvc --> RedisUtil

    DocSvc --> FileUtil
    DocSvc --> Postgres
    DocSvc --> PgVector
    FileUtil --> Postgres
    FileUtil --> PgVector

    ConvSvc --> Postgres
    ConvSvc --> RedisStore
    ConvSvc --> PgVector

    ChatSvc --> Postgres
    ChatSvc --> PgVector
    ChatSvc --> RedisStore
    ChatSvc --> QuotaSvc
    ChatSvc --> CacheUtil
    ChatSvc --> GeminiAPI
    CacheUtil --> PgVector
    QuotaSvc --> RedisStore
    RedisUtil --> RedisStore
    IpFilter --> RedisStore
    PgVector -.->|Embedding Generation| GeminiAPI
```

---

## 4. Functional Requirements

### Authentication & Session Management
1. Users can register a new account using a unique email, a unique username (3–50 characters), and a strong password (at least 8 characters with uppercase, lowercase, digit, and special character) that matches the confirmation password.
2. Users can log in with their email and password to receive short-lived access and long-lived refresh JWTs stored in secure `HttpOnly` (`SameSite=Strict`) cookies, with the refresh token persisted in Redis.
3. Users can refresh an expired session using a valid refresh token cookie, which rotates the token pair and replaces the stored refresh token in Redis.
4. Authenticated users can log out, revoking their refresh token in Redis and clearing authentication cookies.
5. Users can request a password reset link by email (generating a 15-minute reset token in Redis) and reset their password using that token, which invalidates the reset token and any active refresh token.

### User Profile Management
6. Authenticated users can view their own profile information (ID, username, email, and creation timestamp).
7. Authenticated users can update their email and/or username, with duplicate or blank values rejected.
8. Authenticated users can change their password by providing their current password and a matching new password, which invalidates their active refresh token.
9. Authenticated users can delete their account, cascading deletion to their uploaded documents, vector embeddings, and active session tokens.

### Document Ingestion & Management
10. Authenticated users can upload between 1 and 5 supported documents (`.pdf`, `.txt`, `.docx`, up to 10 MB) in a single request; unsupported file types, empty uploads, or oversized files are rejected.
11. Uploaded documents are asynchronously parsed using Apache Tika, split into token chunks, embedded, and stored in PgVector with user and file metadata, while rejecting files with no extractable text.
12. Uploading new documents automatically invalidates the user's cached RAG answers so subsequent queries use the updated document set.
13. Authenticated users can list their uploaded documents with pagination and retrieve details of a specific document they own (blocking access to other users' documents).
14. Authenticated users can delete any document they own, removing both its database record and its associated vector embeddings from PgVector.

### Conversation & Message Management
15. Authenticated users can create titled conversations, list their conversations with pagination, and view any conversation they own.
16. Authenticated users can delete a conversation they own, removing its database messages, Redis chat history, and associated vector cache entries.
17. Authenticated users can retrieve conversation messages using cursor-based pagination with a configurable limit between 1 and 100.
18. Authenticated users can delete their own user messages (automatically deleting the paired assistant reply and cleaning up Redis history and vector cache), while direct deletion of assistant messages is forbidden.

### RAG Querying, Caching, Quotas & Rate Limiting
19. Authenticated users can send a prompt (1–500 characters) within an owned conversation and receive responses streamed in real time via Server-Sent Events (`sources` followed by `delta` chunks).
20. Before calling the LLM, the system checks PgVector for a semantically similar cached answer for the same user (similarity threshold `0.93`) and returns the cached response directly on a hit without consuming token quota.
21. On a cache miss, the system retrieves the top-4 relevant document chunks from PgVector and recent conversation history (up to the last 10 messages) from Redis, rejects queries if the user has no uploaded document context, and streams a grounded answer from the LLM while saving the Q&A pair to the database, Redis history, and semantic cache.
22. Authenticated users can manually clear all of their cached RAG answers.
23. The system tracks each user's token consumption in Redis against a monthly quota of `1,000,000` tokens (30-day TTL) and rejects new LLM queries once the quota is reached.
24. The system enforces per-IP rate limiting (10 requests/minute via Bucket4j) and LLM query rate limiting (5 queries/60 seconds via Resilience4j), rejecting excess traffic with HTTP `429 Too Many Requests`.
25. All endpoints except public authentication, health/info actuator, and API documentation routes require valid JWT authentication, and unauthorized or malformed requests return structured JSON error responses.

---

## 5. Proposed Testing Scope

Currently, the repository contains only a default smoke test (`src/test/java/dev/totos/rag_hub/RagHubApplicationTests.java`), providing an ideal baseline to design and implement a comprehensive testing suite.

### 5.1 In-Scope Modules & Features

| Module / Component | Key Classes | Target Features & Test Focus | Testing Types |
| :--- | :--- | :--- | :--- |
| **Authentication & JWT Security** | `AuthController`, `authService`, `JwtService`, `CookieUtils`, `JwtAuthenticationFilter`, `SecurityConfig` | Registration/login validation, password regex & BCrypt hashing, duplicate detection (`409`), dual cookie flags (`HttpOnly`, `SameSite=Strict`), refresh token rotation & reuse rejection, logout revocation, forgot/reset password token lifecycle, unauthorized access protection (`401`). | Unit (JUnit 5 + Mockito), WebMvc Slice (`@WebMvcTest` + Spring Security Test), Integration |
| **User Profile Management** | `UserController`, `UserService` | `GET/PUT/DELETE /users/me`, `PUT /users/me/password`, blank/empty payload handling, email/username conflict checks, refresh token invalidation on password change, cascading deletion across PostgreSQL, PgVector, and Redis. | Unit, WebMvc Slice, Integration |
| **Document Ingestion Pipeline** | `DocumentController`, `DocumentService`, `ProcessSingleFileUtil` | Extension + MIME-type validation (`.pdf`, `.txt`, `.docx`), file count boundary (`0`, `1`, `5`, `6` files), max file size (`10MB`), empty/unextractable text (`422`), async chunking & metadata tagging, temp file cleanup, paginated listing, user isolation (`404`), cascading vector deletion, post-upload cache invalidation. | Unit, WebMvc Slice, Integration (mocked `VectorStore` & real Tika reader) |
| **Conversation & Message Management** | `ConversationController`, `ConversationService` | CRUD operations, ownership isolation across users, cursor pagination boundaries (`limit = 0, 1, 5, 100, 101`, `cursor = null` vs populated, `hasNext`), `USER` message cascading delete (child `ASSISTANT` + Redis + PgVector) vs `ASSISTANT` delete rejection (`403`). | Unit, Repository (`@DataJpaTest`), WebMvc Slice, Integration |
| **RAG Chat, Semantic Cache & Quota** | `ChatService`, `TokenUsageLimitQuota`, `SaveToCacheUtil` | Semantic cache hit (`>= 0.93`) vs miss paths, empty document context (`404`), SSE event ordering (`sources` -> `delta` -> completion / `error` event on upstream `502`), Redis history trimming (max 10 items), monthly token quota boundaries (`< 1,000,000`, `== 1,000,000`), reactive `StepVerifier` assertions. | Unit (Reactor `StepVerifier` + Mockito), MockWebServer / WireMock for LLM API |
| **Rate Limiting & Error Handling** | `IpRateLimitingFilter`, `RateLimitHandler`, `GlobalExceptionHandler` | Bucket4j per-IP limit (`10/min`) & `X-Rate-Limit-Remaining` header, Resilience4j `ragLlmLimiter` (`5/60s`) fallback (`429`), malformed JSON (`400`), validation field maps, `CompletionException` unwrapping, `MaxUploadSizeExceededException` (`413`). | Unit, WebMvc Slice, Integration |

### 5.2 Testing Levels & Techniques Planned
- **Unit Testing (White-Box):** Isolated service, utility, and filter testing using **JUnit 5**, **Mockito**, and **Project Reactor `StepVerifier`** (for `Mono`/`Flux` reactive streams and SSE events).
- **Black-Box Test Design Techniques:**
  - *Equivalence Partitioning & Boundary Value Analysis* for password strength rules, username lengths (`2, 3, 50, 51`), file upload count (`0, 1, 5, 6`), pagination limits (`0, 1, 100, 101`), message length (`0, 1, 500, 501`), and token quota thresholds (`999,999` vs `1,000,000`).
  - *State Transition Testing* for JWT/refresh-token lifecycle (active -> rotated -> revoked/expired) and password-reset token lifecycle (issued -> consumed/expired).
- **API & Security Slice Testing:** Spring `MockMvc` / `WebTestClient` with `spring-security-test` verifying HTTP status codes, cookie attributes, JSON schemas, CSRF/CORS policies, and cross-user authorization boundaries (IDOR prevention).
- **Integration Testing:** Verifying database queries, transaction rollbacks/after-commit hooks, and Redis/PgVector interactions using mocked external APIs (LLM & SMTP) and containerized or embedded test dependencies.
