# CI Pipeline, Completion Report, Release Recommendation & Retrospective

---

## 1. CI Pipeline Configuration & Execution Evidence

- **Pipeline File:** [../.github/workflows/ci.yml](../.github/workflows/ci.yml)
- **Workflow Behavior:** Triggered on pushes and PRs to `main` on `ubuntu-latest` (JDK 21 Temurin + Docker for Testcontainers). Sequentially executes `./gradlew unitTest`, `webMvcTest`, `repositoryTest`, `integrationTest`, and `test jacocoTestReport`, then uploads `build/reports/tests/` and `build/reports/jacoco/` as workflow artifacts.
- **Execution Evidence — STATUS: VERIFIED (GitHub Actions, `ubuntu-latest`):**

| Run | Trigger | Commit | Result | Notes |
|---|---|---|---|---|
| [`50604272123`](https://github.com/totosborhany/Rag-Tag/actions/runs/50604272123) | push → `main` | `2eaca67` | ❌ failure | Integration step: Spring context failed to load because the gitignored `application.properties` was missing on the runner |
| [`50605135620`](https://github.com/totosborhany/Rag-Tag/actions/runs/50605135620) | push → `main` | `7d64984` | ✅ success | Fix: self-contained `application-test.properties` |
| [`50606340868`](https://github.com/totosborhany/Rag-Tag/actions/runs/50606340868) | pull_request (PR #3) | `e72e03d` | ✅ success (2m 37s) | All 5 steps green: unit, WebMvc, repository, integration, full suite + JaCoCo |
| [`50606672084`](https://github.com/totosborhany/Rag-Tag/actions/runs/50606672084) | push → `main` (merge of PR #3) | `badbf09` | ✅ success | **Current `main`: 408 / 408 tests passing** |

  The first failure is kept as evidence: CI caught a configuration dependency that only showed up on a clean machine.

---

## 2. Completion Report

### Completed & Verified
- **All 6 SUT Modules Covered — 408 / 408 automated tests passing** (`362` unit, `15` repository, `19` WebMvc slice, `12` integration across 26 test classes; `0` failed, `0` skipped).
- **Full Defect Lifecycle (D1–D6):** All 6 validated `@Tag("known-defect")` issues reproduced pre-fix, root-caused, minimally fixed, confirmed 10/10 passing, promoted to regression, and verified with zero side effects.
- **Coverage Verified:** JaCoCo overall coverage increased from `72.96%` to **`94.43%` lines** (`95.34%` instructions, `94.33%` branches, `92.88%` methods), with **100% line coverage** on every key class of all 6 in-scope SUT modules (Table 2).
- **Test Infrastructure Standardized:** Consistent JUnit 5 `@Tag` taxonomy, separated Gradle tasks, shared PostgreSQL (`pgvector/pgvector:pg16`) + Redis (`redis:7-alpine`) Testcontainers, deterministic Tika test config, and aggregated JaCoCo execution data.

### Remaining Pending Items
1. **Open Code-Review Defects (D7–D13):** Logged in [defects-and-regression.md](defects-and-regression.md) (notably D7 high-severity `Conversation#getUserId` infinite recursion).
2. **Performance Benchmarks:** Workload scripts, raw metrics, charts, and interpretation ([performance-testing.md](performance-testing.md)).
3. **Static Analysis Plugins:** Checkstyle/SpotBugs/PMD configuration. *(Remote CI execution is done: see Section 1.)*
4. **Modules 1–3 `@WebMvcTest` / Integration & `EmailService` Unit Tests:** Currently Modules 1–3 have unit + real-Tika coverage only.
5. **Teammate Reflections:** Completion by Amr Mahmoud and Mazen Hatem.

---

## 3. Release Recommendation

### Verdict: **CONDITIONAL NO-GO (Near-Ready — Resolve 2 Remaining Blockers Before Production)**

- **Ready Aspects:** All 6 SUT modules (Req 1–25) are covered by **408/408 passing automated tests** at **`94.43%` line coverage** (`94.33%` branch coverage); all 6 `known-defect` bugs (D1–D6) are fixed, confirmed, and regression-locked; PostgreSQL, PgVector, Redis, Bucket4j (`10/min`), and Resilience4j (`5/60s`) are verified end-to-end against real containers; the CI pipeline is green on `main`.
- **Remaining Blockers:**
  1. Open high-severity defect **D7** (`Conversation#getUserId` infinite recursion) and medium defects **D8–D10**.
  2. No load / latency performance test execution yet ([performance-testing.md](performance-testing.md)).
- **Conditions for GO:** Fix D7 (and triage D8–D10), execute performance benchmarks, and keep CI green on `main` after those fixes.

---

## 4. Project Retrospective

- **What Went Well:** Combining black-box techniques (EP/BVA/state-transition), Reactor `StepVerifier` + embedded HTTP SSE server, real Apache Tika parsing, `@DataJpaTest`, `@WebMvcTest`, and real Testcontainers (`pgvector` + Redis) achieved `94.43%` line coverage and exposed genuine production defects that simple mocks would miss.
- **Challenges Solved:**
  - Upgraded `testcontainers.version = "1.21.4"` to resolve Docker Engine 29+ rejecting Docker API `v1.32`.
  - Added test-only `src/test/resources/tika-config.xml` to eliminate host-dependent `TesseractOCRParser` failures (`ENV-1`).
  - Handled Project Reactor eager assembly vs lazy subscription on `ChatService`'s `.switchIfEmpty(...)` fallback and real HTTP SSE streaming via JDK `HttpServer`.
  - Split `NOT NULL` constraint assertions in `@DataJpaTest` into separate transactions to avoid PostgreSQL `25P02` aborted-transaction errors.
  - Resolved merge residue in `JwtAuthenticationFilterTest` and aligned JUnit `@Tag`/JaCoCo configuration across all modules.
- **Key Lesson:** Agreeing on shared `@Tag` conventions, Gradle tasks, and CI enforcement *before* parallel test implementation prevents merge drift and coverage omissions.
