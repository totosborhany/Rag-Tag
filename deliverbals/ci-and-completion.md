# CI Pipeline, Completion Report, Release Recommendation & Retrospective

---

## 1. CI Pipeline Configuration & Execution Evidence

- **Pipeline File:** [../.github/workflows/ci.yml](../.github/workflows/ci.yml)
- **Workflow Behavior:** Triggered on pushes and PRs to `main` on `ubuntu-latest` (JDK 21 Temurin + Docker for Testcontainers). Sequentially executes `./gradlew unitTest`, `webMvcTest`, `repositoryTest`, `integrationTest`, and `test jacocoTestReport`, then uploads `build/reports/tests/` and `build/reports/jacoco/` as workflow artifacts.
- **Execution Evidence — STATUS: PENDING:** Changes have not yet been committed or pushed to GitHub, so no remote GitHub Actions execution log exists yet. Once pushed, add the verified run URL, run ID, and pass summary here.

---

## 2. Completion Report

### Completed & Verified
- **323 / 323 automated tests passing** (`281` unit, `15` repository, `19` WebMvc slice, `8` integration; `0` failed, `0` skipped).
- **Full Defect Lifecycle (D1–D6):** All 6 validated `@Tag("known-defect")` issues reproduced pre-fix, root-caused, minimally fixed, confirmed 10/10 passing, promoted to regression, and verified with zero side effects.
- **Coverage Verified:** JaCoCo line coverage increased from `72.96%` to **`73.29%`** overall, with **100% line coverage** across all tested Modules 1–4 services, utilities, filters, and controllers (excluding `ConversationController`'s 2 Module 5 delegation methods).
- **Test Infrastructure Standardized:** Consistent JUnit 5 `@Tag` taxonomy, separated Gradle tasks, shared PostgreSQL (`pgvector/pgvector:pg16`) + Redis (`redis:7-alpine`) Testcontainers, deterministic Tika test config, and aggregated JaCoCo execution data.

### Remaining Pending Items
1. **Modules 5–6 Automated Tests:** `ChatService` (SSE, semantic cache, history), `TokenUsageLimitQuota`, `SaveToCacheUtil`, `ChatRequest`, `IpRateLimitingFilter` (`429`), `RateLimitHandler`, Resilience4j limiter, `EmailService`, and dedicated `GlobalExceptionHandler` tests.
2. **Modules 1–3 `@WebMvcTest` & Integration Tests:** Currently Modules 1–3 have unit + real-Tika coverage only.
3. **Open Code-Review Defects (D7–D13):** Logged in [defects-and-regression.md](defects-and-regression.md).
4. **Performance Benchmarks:** Workload scripts, raw metrics, charts, and interpretation ([performance-testing.md](performance-testing.md)).
5. **Remote CI Execution Evidence & Static Analysis Plugins:** GitHub Actions run after push; Checkstyle/SpotBugs/PMD configuration.
6. **Student Reflections:** Final review/completion by all three team members.

---

## 3. Release Recommendation

### Verdict: **CONDITIONAL NO-GO (Do Not Release to Production Yet)**

- **Ready Aspects:** Modules 1–4 core logic (323 tests green), 6 high/medium security & data-integrity defects fixed and regression-locked (D1–D6), and Module 4 end-to-end PostgreSQL/PgVector/Redis behavior verified.
- **Release Blockers:**
  1. Core RAG streaming, semantic cache, token quota, and `429` rate limiting (Modules 5–6) are untested (`ChatService` at `7.1%` line coverage).
  2. Open high-severity defect **D7** (`Conversation#getUserId` infinite recursion) and medium defects **D8–D10** remain unresolved.
  3. Performance testing and remote CI execution have not yet been run.
- **Conditions for GO:** Fix D7 (and triage D8–D10), implement and pass Modules 5–6 tests, run performance benchmarks, and verify a green CI run on `main`.

---

## 4. Project Retrospective

- **What Went Well:** Combining black-box unit techniques (EP/BVA/state-transition), real Apache Tika parsing, `@DataJpaTest`, `@WebMvcTest`, and real Testcontainers (`pgvector` + Redis) exposed genuine bugs that pure mocking would miss. Preserving pre-fix failure logs separately from post-fix confirmation logs kept defect evidence completely auditable.
- **Challenges Solved:**
  - Upgraded `testcontainers.version = "1.21.4"` to resolve Docker Engine 29+ rejecting Docker API `v1.32`.
  - Added test-only `src/test/resources/tika-config.xml` to eliminate host-dependent `TesseractOCRParser` failures (`ENV-1`).
  - Split `NOT NULL` constraint assertions in `@DataJpaTest` into separate transactions to avoid PostgreSQL `25P02` aborted-transaction errors.
  - Resolved branch merge residue in `JwtAuthenticationFilterTest` and aligned JUnit `@Tag`/JaCoCo configuration across team modules.
- **Key Lesson:** Agreeing on shared `@Tag` conventions, Gradle tasks, and CI enforcement *before* parallel test implementation prevents merge drift and coverage omissions.
