# CSC411 Software Verification & Validation — Submission Deliverables

**System Under Test (SUT):** RAG Hub (`dev.totos.rag_hub`, `0.0.1-SNAPSHOT` / `1.0.0`)  
**Stack:** Java 21, Spring Boot 3.3.5, Spring AI `1.0.0-M6`, PostgreSQL 16 (`pgvector`), Redis 7, Testcontainers `1.21.4`, JUnit 5, Mockito, Project Reactor `StepVerifier`, JaCoCo  
**Team:** Ahmed Abdelrahman (`320230152`), Amr Mahmoud (`320230204`), Mazen Hatem (`320230207`)

Source code (`src/main/`) and test code (`src/test/`) remain in their standard Gradle project directories. Existing repository documents ([CSC411_SUT_Documentation_RAG_Hub.pdf](../docs/CSC411_SUT_Documentation_RAG_Hub.pdf), [TERM_PROJECT_PROPOSAL.md](../TERM_PROJECT_PROPOSAL.md), [architecture-diagram.png](../architecture-diagram.png), [TESTING.md](../TESTING.md), and [.github/workflows/ci.yml](../.github/workflows/ci.yml)) are linked directly instead of duplicated.

---

## Contents & Submission Requirement Checklist

| Req. | Deliverable Category | File(s) | Status |
|---|---|---|---|
| **A** | README & Source (version, setup, dependencies, test commands, team) | [../README.md](../README.md), `src/main/`, `src/test/` (30 concrete test classes + `AbstractIntegrationTest`) | **COMPLETE** |
| **B** | Planning & Review (test plan, risk register, requirements, architecture, review findings, static analysis) | [planning-and-design.md](planning-and-design.md), [SUT PDF](../docs/CSC411_SUT_Documentation_RAG_Hub.pdf), [architecture-diagram.png](../architecture-diagram.png), [evidence/static-analysis/](evidence/static-analysis/) | **COMPLETE** (Checkstyle 67 / PMD 69 / SpotBugs 35 findings, triaged; SpotBugs confirmed D7 & D12) |
| **C** | Test Design & Traceability (EP/BVA, decision tables, state models, test cases, traceability matrix) | [test-design-and-traceability.md](test-design-and-traceability.md), [../INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md) | **COMPLETE** (All 6 modules / Req 1–25 covered; PR #5 integration suite linked) |
| **D** | Automated Tests & Evidence (test levels, execution results, TDD/ATDD/BDD, initial & final coverage) | [testing-and-coverage.md](testing-and-coverage.md), [evidence/regression-test-run.log](evidence/regression-test-run.log), [evidence/jacoco-initial.csv](evidence/jacoco-initial.csv), [evidence/jacoco-final.csv](evidence/jacoco-final.csv) | **PARTIAL** (Current source: **420 JUnit tests / 30 classes** after PR #5; archived log & JaCoCo CSV are pre-PR #5: **408/408**, **94.43% lines**, re-run with Docker to refresh; system-level black-box 78/82 with 4 findings; BDD scenarios are Gherkin specs with no Cucumber runner) |
| **E** | Performance Evidence (workload scripts, raw measurements, charts, interpretation) | [performance-testing.md](performance-testing.md), [../performance/](../performance/), [evidence/performance/](evidence/performance/) | **COMPLETE** (4 workloads, 227,039 requests, 0 % errors, 2 comparison charts) |
| **F** | Defect & Regression Evidence (register, reproduction, RCA, fixes, confirmation, regression) | [defects-and-regression.md](defects-and-regression.md), [evidence/defect-reproduction-initial.txt](evidence/defect-reproduction-initial.txt), [evidence/defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt), [evidence/regression-test-run.log](evidence/regression-test-run.log) | **COMPLETE** (D1–D6 closed; D7–D17 open) |
| **G** | CI & Completion (CI config, execution evidence, completion report, release recommendation, retrospective) | [ci-and-completion.md](ci-and-completion.md), [../.github/workflows/ci.yml](../.github/workflows/ci.yml) | **COMPLETE** (`verify` + `blackbox` jobs recorded at `2f86125`: [run 50609462877](https://github.com/totosborhany/Rag-Tag/actions/runs/50609462877); PR #5/#6 merged after that run) |
| **H** | Individual Reflections (one per team member) | [reflection-ahmed-abdelrahman.md](reflection-ahmed-abdelrahman.md), [reflection-amr-mahmoud.md](reflection-amr-mahmoud.md), [reflection-mazen-hatem.md](reflection-mazen-hatem.md) | **COMPLETE** (All 3 team members complete) |

## Supporting Raw Evidence (`deliverbals/evidence/`)
1. [evidence/defect-reproduction-initial.txt](evidence/defect-reproduction-initial.txt) — Pre-fix failing `./gradlew defectTest` output (D1–D6).
2. [evidence/defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt) — Post-fix passing `./gradlew defectTest` confirmation (10/10 passed).
3. [evidence/regression-test-run.log](evidence/regression-test-run.log) — Pre-PR #5 full `./gradlew clean test jacocoTestReport` log (**408/408 passed**; refresh with Docker for post-PR #5 420 tests).
4. [evidence/jacoco-initial.csv](evidence/jacoco-initial.csv) — Pre-fix baseline JaCoCo coverage CSV (`72.96%` lines).
5. [evidence/jacoco-final.csv](evidence/jacoco-final.csv) — Post-fix final JaCoCo coverage CSV (**`94.43%` lines**, `94.33%` branches).
6. [evidence/performance/](evidence/performance/) — Performance raw data (`raw_requests.csv.gz`, 227,039 requests), `summary.csv`, `server_resources.csv`, `environment.json`, the generator-ceiling diagnostic, and the 2 comparison charts.
7. [evidence/static-analysis/](evidence/static-analysis/) — Checkstyle, PMD and SpotBugs reports (XML + HTML) from `./gradlew staticAnalysis`.
8. [evidence/blackbox/](evidence/blackbox/) — Own run of the black-box `pytest` suite (`-m "not rag"`): log and HTML report (78 passed, 4 failed).
