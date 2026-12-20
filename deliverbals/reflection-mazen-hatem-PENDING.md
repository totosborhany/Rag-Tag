# Individual Reflection — Mazen Hatem (ID: 320230207)

> **STATUS: PENDING STUDENT COMPLETION (Challenges & Lessons)**
> The *Contributions & Links* section below is filled in from the Git history and can be verified there.
> **Challenges Faced** and **Lessons Learned** are personal and must be written by Mazen before submission.

## Contributions & Links to Work (verified from Git history)

| Commit / PR | Date | Contribution |
|---|---|---|
| `a9c7979` | 2026-12-20 | **Modules 1–3 unit suite** (234 JUnit 5 + Mockito tests): Auth & JWT Security, User Profile Management, Document Ingestion with real Apache Tika/PDFBox/POI parsing. EP/BVA (username 2/3/50/51, password 7/8 and character classes, file count 0/1/5/6) and state-transition tests (refresh token active → rotated → revoked/expired; reset token issued → consumed/expired). Found defects **D1–D6** and wrote the 6 `@Tag("known-defect")` tests that exposed them. Added the `unitTest` / `defectTest` Gradle tasks and JaCoCo, and fixed the `SecurityConfig` compile error on `main`. Documented in [TESTING.md](../TESTING.md). |
| `05307e3` ([PR #3](https://github.com/totosborhany/Rag-Tag/pull/3)) | 2026-12-20 | **Unit gap closure for Modules 4–6**: new [`ConversationControllerTest`](../src/test/java/dev/totos/rag_hub/controllers/ConversationControllerTest.java) (24 tests, incl. the SSE chat endpoint with `StepVerifier`) and 8 branch-gap tests in `ChatServiceTest`, `AuthControllerTest`, `SaveToCacheUtilTest`, `ProcessSingleFileUtilTest`. Unit suite 330 → 362; coverage 93.66% → 94.43% lines, 90.72% → 94.33% branches. |
| `e72e03d`, `c37c0c5` ([PR #3](https://github.com/totosborhany/Rag-Tag/pull/3), [PR #4](https://github.com/totosborhany/Rag-Tag/pull/4)) | 2026-12-20 | Kept the deliverables consistent with real executions: test counts, JaCoCo evidence, traceability row TC-24, and the GitHub Actions CI run evidence. |
| Deliverables E & static analysis (this PR) | 2026-12-20 | [Performance testing](performance-testing.md) (workload script, raw data, charts, interpretation) and the Checkstyle / PMD / SpotBugs [static-analysis output](planning-and-design.md#6-static-analysis-output). |

## Challenges Faced
- *[PENDING: To be written by Mazen Hatem.]*

## Lessons Learned
- *[PENDING: To be written by Mazen Hatem.]*
