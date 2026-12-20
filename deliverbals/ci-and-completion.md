# CI Pipeline, Completion Report, Release Recommendation & Retrospective

---

## 1. CI Pipeline Configuration & Execution Evidence

- **Pipeline File:** [../.github/workflows/ci.yml](../.github/workflows/ci.yml)
- **Workflow Behavior:** Triggered on pushes and PRs to `main` on `ubuntu-latest`. Two jobs:
  - **`verify`** (JDK 21 Temurin + Docker for Testcontainers): runs `./gradlew unitTest`, `webMvcTest`, `repositoryTest`, `integrationTest`, and `test jacocoTestReport` in sequence, then uploads `build/reports/tests/` and `build/reports/jacoco/`.
  - **`blackbox`** (added by Amr, `3e6e123`): starts PostgreSQL + Redis service containers, builds and starts the JAR, runs the `pytest` black-box suite (`-m "not rag"` when no `GEMINI_API_KEY` secret is set), and uploads the HTML report and server log.
  - ⚠️ The black-box `pytest` step uses `continue-on-error: true`, so the job shows green even though **4 of 82 black-box tests fail** (D9, D16, D17 and one test-oracle error; see [defects-and-regression.md §4](defects-and-regression.md#4-black-box-system-level-findings)). Remove that flag once D16/D17 are fixed and the oracle is corrected, so CI really gates on system-level results.
- **Execution Evidence — STATUS: VERIFIED (GitHub Actions, `ubuntu-latest`):**

| Run | Trigger | Commit | Result | Notes |
|---|---|---|---|---|
| [`50604272123`](https://github.com/totosborhany/Rag-Tag/actions/runs/50604272123) | push → `main` | `2eaca67` | ❌ failure | Integration step: Spring context failed to load because the gitignored `application.properties` was missing on the runner |
| [`50605135620`](https://github.com/totosborhany/Rag-Tag/actions/runs/50605135620) | push → `main` | `7d64984` | ✅ success | Fix: self-contained `application-test.properties` |
| [`50606340868`](https://github.com/totosborhany/Rag-Tag/actions/runs/50606340868) | pull_request (PR #3) | `e72e03d` | ✅ success (2m 37s) | All 5 steps green: unit, WebMvc, repository, integration, full suite + JaCoCo |
| [`50606672084`](https://github.com/totosborhany/Rag-Tag/actions/runs/50606672084) | push → `main` (merge of PR #3) | `badbf09` | ✅ success | 408 / 408 JUnit tests passing |
| [`50609462877`](https://github.com/totosborhany/Rag-Tag/actions/runs/50609462877) | push → `main` | `2f86125` | ✅ both jobs | `verify`: 408 / 408 · `blackbox`: **78 passed, 4 failed** (masked by `continue-on-error`), 16 `rag` deselected. The same result was reproduced locally ([log](evidence/blackbox/pytest-run.log)). **Note:** PR #5 (`cd613ad`) and PR #6 (`913e153`) merged after this run; record a fresh Actions run URL for `HEAD` (`913e153`+). |

  The first failure is kept as evidence: CI caught a configuration dependency that only showed up on a clean machine.

---

## 2. Completion Report

### Completed & Verified
- **All 6 SUT Modules Covered:** **420** JUnit tests across **30** concrete classes in current `main` after PR #5 (`362` unit, `15` repository, `19` WebMvc slice, `24` integration). Archived pre-PR #5 log: **408 / 408 passing** (`0` failed, `0` skipped).
- **Full Defect Lifecycle (D1–D6):** All 6 validated `@Tag("known-defect")` issues reproduced pre-fix, root-caused, minimally fixed, confirmed 10/10 passing, promoted to regression, and verified with zero side effects.
- **Coverage Verified:** JaCoCo overall coverage increased from `72.96%` to **`94.43%` lines** (`95.34%` instructions, `94.33%` branches, `92.88%` methods), with **100% line coverage** on every key class of all 6 in-scope SUT modules (Table 2).
- **System-Level Black-Box Suite:** 98 `pytest` tests (EP/BVA + state transitions) over HTTP/SSE, run in CI and locally. They found D16 and D17 and independently reproduced D9.
- **Performance Evidence:** 4 workloads, 227,039 measured requests, 0 % errors, with charts and interpretation ([performance-testing.md](performance-testing.md)). The cursor-pagination index is worth 20–31× at 100k messages; login capacity is ≈150/s (CPU-bound BCrypt); rate limiting is exact under a 50-request burst.
- **Static Analysis:** Checkstyle, PMD and SpotBugs via `./gradlew staticAnalysis` (67 / 69 / 35 findings, triaged). SpotBugs independently **confirmed D7 and D12** and found D14 and D15 ([planning-and-design.md §6](planning-and-design.md#6-static-analysis-output)).
- **Test Infrastructure Standardized:** Consistent JUnit 5 `@Tag` taxonomy, separated Gradle tasks, shared PostgreSQL (`pgvector/pgvector:pg16`) + Redis (`redis:7-alpine`) Testcontainers, deterministic Tika test config, and aggregated JaCoCo execution data.

### Remaining Pending Items
1. **Open Defects (D7–D17):** logged in [defects-and-regression.md](defects-and-regression.md). The most important are D7 (high: `Conversation#getUserId` infinite recursion) and D16/D17 (missing request input returns `500`).
2. **Modules 1–3 `@WebMvcTest` slice tests & `EmailService` unit test:** Modules 1–3 are covered by unit tests (real Tika), the system-level black-box suite, and the **merged Spring Boot integration suite** ([PR #5](https://github.com/totosborhany/Rag-Tag/pull/5), `cd613ad`, [INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md), incl. mocked SMTP for `EmailService`).
3. **Black-box CI gating:** correct the forgot-password test oracle (expect `200`) and remove `continue-on-error` from the `blackbox` job.
4. **Evidence refresh for `HEAD` (`913e153`):** re-run `./gradlew clean test jacocoTestReport` with Docker to refresh `regression-test-run.log` and `jacoco-final.csv` (from 408 to 420 tests), and record the post-merge GitHub Actions run URL. *(All 3 individual reflections are now completed.)*

---

## 3. Release Recommendation

### Verdict: **CONDITIONAL NO-GO (Near-Ready — Fix the Open Correctness Defects Before Production)**

- **Ready Aspects:** All 6 SUT modules (Req 1–25) are covered by **420 JUnit tests** in current `main` (archived pre-PR #5 run: **408/408 passing** at **`94.43%` line coverage**, `94.33%` branch), plus 78 passing system-level black-box tests. All 6 `known-defect` bugs (D1–D6) are fixed, confirmed and regression-locked. PostgreSQL, PgVector, Redis, Bucket4j (`10/min`) and Resilience4j (`5/60s`) are verified end-to-end against real containers, and CI is green on `main`. **Performance shows no blocker:** 0 % errors in all workloads, p95 ≤ 35 ms for the CRUD API at 50 concurrent users, index-backed pagination flat at ≈1 ms up to 100k messages, and exact rate-limit enforcement under burst.
- **Remaining Blockers:**
  1. **D7** (high): `Conversation#getUserId` infinite recursion (also flagged by SpotBugs).
  2. **D16 / D17** (medium): missing request parameter or multipart part returns `500` instead of `400`. This violates the structured-error contract of Req 25.
  3. **D8–D10** (medium): triage required (wrong `@Param` import, `200 []` for unowned conversations, cursor tie-breaker).
- **Conditions for GO:** Fix D7, D16 and D17; triage D8–D10; make the `blackbox` CI step blocking; keep CI green on `main`.

---

## 4. Project Retrospective

- **What Went Well:** Combining black-box techniques (EP/BVA/state-transition), Reactor `StepVerifier` + embedded HTTP SSE server, real Apache Tika parsing, `@DataJpaTest`, `@WebMvcTest`, and real Testcontainers (`pgvector` + Redis) achieved `94.43%` line coverage and exposed genuine production defects that simple mocks would miss.
- **Challenges Solved:**
  - Upgraded `testcontainers.version = "1.21.4"` to resolve Docker Engine 29+ rejecting Docker API `v1.32`.
  - Added test-only `src/test/resources/tika-config.xml` to eliminate host-dependent `TesseractOCRParser` failures (`ENV-1`).
  - Handled Project Reactor eager assembly vs lazy subscription on `ChatService`'s `.switchIfEmpty(...)` fallback and real HTTP SSE streaming via JDK `HttpServer`.
  - Split `NOT NULL` constraint assertions in `@DataJpaTest` into separate transactions to avoid PostgreSQL `25P02` aborted-transaction errors.
  - Resolved merge residue in `JwtAuthenticationFilterTest` and aligned JUnit `@Tag`/JaCoCo configuration across all modules.
  - Load-testing against a per-IP rate limiter (10 req/min) without disabling it: each simulated client gets its own loopback source address. This is the same technique the black-box suite uses for test isolation.
  - Found that the first W1 throughput plateau was the single-process Python load generator (GIL, 1 core), not the server, by running one vs. two generator processes back to back.
  - SpotBugs crashed (`NoSuchMethodError` in BCEL) because the Spring Boot BOM pinned `commons-lang3` on the tool's own classpath. Fixed by configuration-specific dependency management for the `spotbugs` configuration only.
- **Key Lesson:** Agreeing on shared `@Tag` conventions, Gradle tasks, and CI enforcement *before* parallel test implementation prevents merge drift and coverage omissions.
