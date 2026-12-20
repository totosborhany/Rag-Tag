# RAG Hub

**RAG Hub** is a high-performance, enterprise-grade Spring Boot engine engineered for Retrieval-Augmented Generation (RAG). Built on Java 21, it provides asynchronous document parsing, vector database ingestion, k-NN similarity context retrieval, and low-latency Server-Sent Events (SSE) token streaming—delivering grounded, zero-hallucination AI responses with exact source attributions.

---

## Architecture Overview

```
                      ┌────────────────────────────────────────────────────────┐
                      │                   INGESTION PIPELINE                   │
                      │                                                        │
┌──────────────┐      │  ┌────────────┐    ┌───────────┐    ┌───────────────┐  │      ┌──────────────┐
│  Multi-Format│      │  │  Document  │    │ Token     │    │ Embedding     │  │      │ Vector Store │
│  Documents   ├─────►│  │  Parser    ├───►│ Chunking  ├───►│ Generation    ├──┼─────►│ (Pgvector /  │
│ (.pdf,.docx,.txt) │      │  │            │    │ & Overlap │    │ (Spring AI)   │  │      │  Qdrant)     │
└──────────────┘      │  └────────────┘    └───────────┘    └───────────────┘  │      └──────┬───────┘
                      └────────────────────────────────────────────────────────┘             │
                                                                                             │ k-NN Search
                      ┌────────────────────────────────────────────────────────┐             │
                      │                   RETRIEVAL & INFERENCE                │             │
┌──────────────┐      │  ┌────────────┐    ┌───────────┐    ┌───────────────┐  │             │
│ Client message │      │  │  Security  │    │ Redis     │    │ Context       │◄─┼─────────────┘
│  (HTTP/POST) ├─────►│  │  Filter    ├───►│ Cache     ├───►│ Augmentation  │  │
└──────────────┘      │  │  (JWT)     │    │ Layer     │    │ & Prompting   │  │
                      │  └────────────┘    └───────────┘    └──────┬────────┘  │
                      └────────────────────────────────────────────────────┼───┘
                                                                           │
                                                                           ▼
                                                                  ┌─────────────────┐
                                                                  │ LLM API         │
                                                                  │ (Gemini/OpenAI) │
                                                                  └────────┬────────┘
                                                                           │
                                                                           ▼
                                                                  ┌─────────────────┐
                                                                  │ SSE Stream      │
                                                                  │ (delta/sources) │
                                                                  └─────────────────┘

```

---

## Core Capabilities

* **Asynchronous Document Ingestion:** Multi-format file processing (`.pdf`, `.docx`, `.txt`) with configurable token-chunking windows, overlap thresholds, and automated embedding generation.
* **Vector Similarity Retrieval:** Fast k-Nearest Neighbors (k-NN) similarity searches over indexed embeddings with configurable distance metrics to filter out irrelevant context.
* **Real-time SSE Streaming:** Asynchronous token streaming over HTTP POST (`text/event-stream`), delivering chunked model responses and source attribution arrays (`sources` event) with minimal time-to-first-token (TTFT).
* **Multi-Tier Caching:** Redis-backed query caching and session state management to eliminate redundant model calls and reduce API overhead.
* **Hardened Dual-Token Security:** Spring Security integration featuring HttpOnly, `SameSite=Strict` JWT cookies (`accessToken`, `refreshToken`) with atomic token rotation and revocation.

---

## Tech Stack

| Domain | Technology |
| --- | --- |
| **Language & Runtime** | Java 21 (Virtual Threads / Loom ready) |
| **Framework** | Spring Boot 3.x, Spring AI, Spring Security, Spring WebFlux / Reactive Web |
| **Build System** | Gradle |
| **Caching & Messaging** | Redis |
| **Vector Database** | Pgvector / Qdrant / Pinecone |
| **Authentication** | JWT (Dual-Token in HttpOnly Cookies) |

---

## System Workflows

### 1. Document Ingestion & Indexing

1. **Validation:** Uploaded payloads are validated against max file size limits and MIME-type constraints.
2. **Parsing & Chunking:** Documents are converted into text streams and split into overlapping token chunks to preserve context boundaries.
3. **Embedding & Storage:** Chunks are vectorized using standard embedding models and written to the vector store along with metadata (`filename`, `userId`, `timestamp`).

### 2. Context-Augmented Query & Streaming

1. **Cache Check:** incoming query hashes are evaluated against Redis.
2. **Vector Search:** On cache miss, a k-NN search yields the top-$k$ relevant text blocks matching the user prompt.
3. **Prompt Assembly:** Retrieved blocks are wrapped into system instructions and sent to the LLM backend.
4. **SSE Event Emission:**
* `event: sources` — Dispatches array of source document metadata.
* `event: delta` — Streams word/token increments asynchronously.



---

## Security Model

```
Browser / Client                          Spring Security Filter                        Auth Controller
   │                                                 │                                         │
   │─── POST /auth/refresh (Cookies Attached) ──────►│                                         │
   │                                                 │─── Validate Refresh Token ─────────────►│
   │                                                 │                                         │ Atomic Token
   │                                                 │                                         │ Rotation
   │◄── 200 OK (New HttpOnly Cookies Set) ───────────│◄────────────────────────────────────────│

```

* **Mitigated Vectors:** HttpOnly flags prevent client-side JavaScript access (XSS defense); `SameSite=Strict` mitigates CSRF.
* **Atomic Rotation:** Reissuing a refresh token invalidates the predecessor in Redis, revoking compromised sessions instantly.

---

## Getting Started

### Prerequisites

* **Java 21 JDK** or higher
* **Gradle 9.5.1** (wrapper `./gradlew` included)

### Local Setup

1. **Clone the repository:**
```bash
git clone https://github.com/totosborhany/Rag-Tag
cd Rag-Tag

```


2. **Configure application properties:**
   Create a `application.properties` file in the root directory or add these if it exists :
```env
# ===================================================================
# Server & Application Configuration
# ===================================================================
server.port=8080
spring.application.name=rag-hub
spring.docker.compose.enabled=false
spring.threads.virtual.enabled=true

# Error Handling
server.error.include-stacktrace=never
server.error.include-message=always
server.error.include-binding-errors=never

# ===================================================================
# Database Connection (PostgreSQL / Supabase)
# ===================================================================
spring.datasource.url=${DB_URL:jdbc:postgresql://localhost:5432/postgres?prepareThreshold=0}
spring.datasource.username=${DB_USERNAME:postgres}
spring.datasource.password=${DB_PASSWORD:your_db_password}

# JPA & Hibernate Settings
spring.jpa.hibernate.ddl-auto=update
spring.jpa.show-sql=false

# ===================================================================
# Redis Connection (Caching & Session Management)
# ===================================================================
spring.data.redis.host=${REDIS_HOST:localhost}
spring.data.redis.port=${REDIS_PORT:6379}

# ===================================================================
# Spring AI Configuration (Gemini API via OpenAI Compatibility)
# ===================================================================
spring.ai.openai.api-key=${GEMINI_API_KEY:your_gemini_api_key}
spring.ai.openai.base-url=https://generativelanguage.googleapis.com/v1beta/openai
spring.ai.openai.chat.options.model=gemini-2.5-flash
spring.ai.openai.chat.enabled=true

# Disable default OpenAI starter embedding auto-configuration
spring.ai.openai.embedding.enabled=false

# ===================================================================
# Spring AI Embedding Configuration (Google GenAI Native)
# ===================================================================
spring.ai.google.genai.api-key=${GEMINI_API_KEY:your_gemini_api_key}
spring.ai.google.genai.embedding.text.model=text-embedding-001

# ===================================================================
# Spring AI VectorStore (PgVector)
# ===================================================================
spring.ai.vectorstore.pgvector.table-name=vector_store
spring.ai.vectorstore.pgvector.dimensions=768
spring.ai.vectorstore.pgvector.initialize-schema=true

# ===================================================================
# Security & JWT Verification
# ===================================================================
# OAuth2 Resource Server (Supabase JWKS integration)
spring.security.oauth2.resourceserver.jwt.jwk-set-uri=${JWKS_URI:https://your-project.supabase.co/auth/v1/.well-known/jwks.json}

# Local JWT Configuration
jwt.access-secret=${JWT_ACCESS_SECRET:your_base64_or_hex_access_secret_min_256_bits}
jwt.access-expiration=900000
jwt.refresh-secret=${JWT_REFRESH_SECRET:your_base64_or_hex_refresh_secret_min_256_bits}
jwt.refresh-expiration=604800000

# ===================================================================
# Resilience4j Rate Limiter
# ===================================================================
resilience4j.ratelimiter.instances.ragLlmLimiter.limitForPeriod=5
resilience4j.ratelimiter.instances.ragLlmLimiter.limitRefreshPeriod=60s
resilience4j.ratelimiter.instances.ragLlmLimiter.timeoutDuration=0s

# ===================================================================
# Mail Configuration
# ===================================================================
spring.mail.host=smtp.gmail.com
spring.mail.port=587
spring.mail.username=${MAIL_USERNAME:your-email@gmail.com}
spring.mail.password=${MAIL_PASSWORD:your-app-password}
spring.mail.properties.mail.smtp.auth=true
spring.mail.properties.mail.smtp.starttls.enable=true

# ===================================================================
# File Upload Limits
# ===================================================================
spring.servlet.multipart.max-file-size=10MB
spring.servlet.multipart.max-request-size=10MB

# ===================================================================
# Actuator & API Documentation
# ===================================================================
management.endpoints.web.exposure.include=health,info
management.endpoint.health.show-details=always
springdoc.enable-spring-data-web-support=true

info.app.name=RAG Hub
info.app.version=1.0.0
info.app.description=Enterprise RAG Engine Service
```




3. **Build and run the application:**
```bash
./gradlew bootRun
```

### Running with Docker (Recommended)

1. **Create an environment file from the template:**
```bash
cp .env.example .env
```
Fill in `GEMINI_API_KEY`, `JWT_ACCESS_SECRET`, and `JWT_REFRESH_SECRET` (and optionally mail credentials) in `.env`.

2. **Build and start the full stack (App + PostgreSQL/pgvector + Redis):**
```bash
docker compose up --build -d
```

3. **Verify health and view logs:**
```bash
curl http://localhost:8080/actuator/health
docker compose logs -f app
```

4. **Stop the stack:**
```bash
docker compose down        # keeps database and Redis volumes
docker compose down -v     # removes volumes as well
```

---

## System Version & Key Dependencies

- **Application Version:** `0.0.1-SNAPSHOT` (`info.app.version=1.0.0`)
- **Runtime & Framework:** Java 21, Spring Boot `3.3.5`, Spring AI `1.0.0-M6`
- **Core Dependencies (`build.gradle`):**
  - Spring Boot Starters: Web, WebFlux, Security, Data JPA, Data Redis (+ Reactive), Validation, Actuator, AOP, Mail
  - Spring AI: OpenAI Starter (Gemini OpenAI-compatible API), PgVector Store Starter, Apache Tika Document Reader
  - Security & Resilience: `jjwt 0.12.5`, `bucket4j-core` / `bucket4j-redis 8.10.1`, `resilience4j-spring-boot3 2.2.0`
  - Database & API Docs: PostgreSQL JDBC driver, SpringDoc OpenAPI `2.6.0`, Lombok
  - Testing & Coverage: JUnit 5, Mockito, AssertJ, Spring Security Test, OkHttp `mockwebserver 4.12.0`, Testcontainers `1.21.4` (`pgvector/pgvector:pg16`, `redis:7-alpine`), JaCoCo
  - Static Analysis: Checkstyle `14.5.0`, PMD `7.30.0`, SpotBugs `4.10.5` (Gradle plugin `6.5.15`)
  - System & Performance Testing: `pytest` + `httpx` (black-box suite), Python standard library load driver + `matplotlib` charts (`performance/`)

---

## Running Automated Tests (CSC411 V&V)

Requires **JDK 21** (and a running **Docker** daemon for Testcontainers repository and integration suites).

| Command | Scope |
|---|---|
| `./gradlew test` | Runs the complete non-defect suite across all test levels (420 tests across 30 concrete classes, excludes `known-defect`; archived log is pre-PR #5 at 408 tests) |
| `./gradlew unitTest` | Runs isolated JUnit 5 + Mockito + `StepVerifier` unit tests (`@Tag("unit")`, 362 tests) and generates JaCoCo report |
| `./gradlew repositoryTest` | Runs `@DataJpaTest` repository tests against PostgreSQL Testcontainer (`@Tag("repository")`, 15 tests) |
| `./gradlew webMvcTest` | Runs `@WebMvcTest` controller + Spring Security slice tests (`@Tag("webmvc")`, 19 tests) |
| `./gradlew integrationTest` | Runs `@SpringBootTest` end-to-end integration tests with PostgreSQL/PgVector & Redis (`@Tag("integration")`, 24 tests across 7 classes) |
| `./gradlew defectTest` | Runs tests explicitly tagged `@Tag("known-defect")` (`ignoreFailures = true`) |
| `./gradlew test jacocoTestReport` | Runs full suite and writes aggregated JaCoCo HTML/XML/CSV coverage reports to `build/reports/jacoco/test/` |
| `pytest blackbox_tests -m "not rag"` | System-level black-box suite over HTTP/SSE against a running server (`RAG_HUB_BASE_URL`, default `http://127.0.0.1:8080`). Setup: [blackbox_tests/README.md](blackbox_tests/README.md) |
| `./gradlew staticAnalysis` | Checkstyle, PMD and SpotBugs on `src/main`; reports in `build/reports/{checkstyle,pmd,spotbugs}/` (findings are reported, not enforced) |
| `python3 performance/loadtest.py --server-pid <pid>` | Performance workloads W1–W4 against a running server; see [deliverbals/performance-testing.md](deliverbals/performance-testing.md#2-workload-script--configuration) for the full setup |

---

## Team Members & Contributions (CSC411 Term Project)

| Student Name | Student ID | Verified Contributions |
|---|---|---|
| **Ahmed Abdelrahman** | `320230152` | RAG Hub backend implementation, SUT documentation, **Modules 4, 5 & 6** test suites (Conversation & Message Management 4-layer suite; RAG Chat SSE, Semantic Cache & Quota `StepVerifier` suite; Bucket4j/Resilience4j Rate Limiting & `GlobalExceptionHandler` unit + integration suites), Testcontainers & Gradle/JaCoCo infrastructure, D1–D6 defect fixes & regression verification, `deliverbals/` organization |
| **Mazen Hatem** | `320230207` | **Modules 1–3** unit test suite (234 tests across Auth, User Profile, Document Ingestion + real Tika parsing), EP/BVA & state-transition design, discovery of defects D1–D6 (`TESTING.md`), initial JaCoCo/Gradle unit task setup, `SecurityConfig` compile fix; unit gap closure for Modules 4–6 (`ConversationControllerTest` + branch tests, PR #3); performance testing (deliverable E) and Checkstyle/PMD/SpotBugs static analysis |
| **Amr Mahmoud** | `320230204` | **System-level black-box suite** ([`blackbox_tests/`](blackbox_tests/): `pytest` + `httpx`, 98 EP/BVA and state-transition tests over HTTP/SSE, [specification](blackbox_tests/TEST_SPECIFICATION.md) with state diagrams), the CI `blackbox` job, and the **Spring Boot integration test suite** ([PR #5](https://github.com/totosborhany/Rag-Tag/pull/5), merged as `cd613ad`: 12 tests across 4 classes, [INTEGRATION_TEST_SPECIFICATION.md](INTEGRATION_TEST_SPECIFICATION.md)) |

---

## CSC411 Submission Artifacts

All verification and validation deliverables are organized in a flat structure under [`deliverbals/`](deliverbals/README.md):
- **Index & Checklist:** [`deliverbals/README.md`](deliverbals/README.md)
- **Planning, Architecture, Risks & Review:** [`deliverbals/planning-and-design.md`](deliverbals/planning-and-design.md)
- **Test Design & Traceability:** [`deliverbals/test-design-and-traceability.md`](deliverbals/test-design-and-traceability.md)
- **Automated Testing & Coverage:** [`deliverbals/testing-and-coverage.md`](deliverbals/testing-and-coverage.md)
- **Performance Testing:** [`deliverbals/performance-testing.md`](deliverbals/performance-testing.md) (scripts in [`performance/`](performance/))
- **Defects & Regression (D1–D6 fixed, D7–D17 open):** [`deliverbals/defects-and-regression.md`](deliverbals/defects-and-regression.md)
- **CI, Completion & Release Recommendation:** [`deliverbals/ci-and-completion.md`](deliverbals/ci-and-completion.md)
- **Individual Reflections:** [`reflection-ahmed-abdelrahman.md`](deliverbals/reflection-ahmed-abdelrahman.md), [`reflection-amr-mahmoud.md`](deliverbals/reflection-amr-mahmoud.md), [`reflection-mazen-hatem.md`](deliverbals/reflection-mazen-hatem.md)
- **Supporting Raw Evidence:** [`deliverbals/evidence/`](deliverbals/evidence/)



