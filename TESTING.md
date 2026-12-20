# RAG Hub – Unit Test Suite (CSC411 V&V, Modules 1–3)

Unit tests for the first three in-scope modules of the SUT documentation (Section 4.1, Table 2):

1. **Authentication & JWT Security**
2. **User Profile Management**
3. **Document Ingestion Pipeline**

Stack: JUnit 5, Mockito, AssertJ, Hibernate Validator, Spring `mock-web`, plus the real Apache Tika, PDFBox and POI for document parsing.
No Spring context, database, Redis, SMTP or LLM is needed.

## How to run

Requires **JDK 21**. Gradle finds it in `~/.jdks`, or you can set `JAVA_HOME`.

| Command | What it does |
|---|---|
| `./gradlew unitTest` | Runs all 362 unit tests for Modules 1–6 (tag `unit`), then writes the coverage report |
| `./gradlew webMvcTest` / `repositoryTest` / `integrationTest` | Runs the slice, `@DataJpaTest` and `@SpringBootTest` levels. Repository and integration tests need Docker (Testcontainers) |
| `./gradlew test` | Runs all 408 tests at every level (excludes tag `known-defect`) |
| `./gradlew defectTest` | Runs tests tagged `known-defect`. D1–D6 are fixed and their tests were promoted into the normal suite, so this currently runs 0 tests |
| `./gradlew jacocoTestReport` | Coverage report → `build/reports/jacoco/test/html/index.html` |

Test reports: `build/reports/tests/<task>/index.html`.

> This file documents Modules 1–3 in detail. For Modules 4–6, the full traceability matrix and the current results,
> see [deliverbals/testing-and-coverage.md](deliverbals/testing-and-coverage.md) and
> [deliverbals/test-design-and-traceability.md](deliverbals/test-design-and-traceability.md).

## Traceability

| Module | Test class | Class(es) under test | Req. | Techniques |
|---|---|---|---|---|
| 1 | `service/JwtServiceTest` | `JwtService` | 2, 3, 4, 25 | White-box, **state transition** (active → rotated → revoked / expired) |
| 1 | `service/AuthServiceTest` | `authService`, `SecurityConfig#passwordEncoder` | 1, 2, 5 | White-box, **state transition** (reset token issued → consumed / expired), BCrypt |
| 1 | `controllers/AuthControllerTest` | `AuthController` | 1–5 | 409 duplicate, cookie flags, rotation and reuse rejection, logout revocation |
| 1 | `utils/CookieUtilsTest` | `CookieUtils` | 2, 3, 4 | HttpOnly / Secure / SameSite=Strict, path, max-age |
| 1 | `utils/RedisUtilTest` | `RedisUtil` | 2–5 | Key naming, 7-day and 15-minute TTLs |
| 1 | `security/JwtAuthenticationFilterTest` | `JwtAuthenticationFilter`, `DelegatingAuthenticationEntryPoint` | 25 | Branch coverage, 401 structured JSON |
| 1 | `records/AuthRequestValidationTest` | `RegisterRequest`, `LoginRequest`, `ResetPasswordRecord` | 1, 2, 5 | **EP + BVA** (username 2/3/50/51, password 7/8, character classes) |
| 2 | `service/UserServiceTest` | `UserService` | 6–9 | Conflict checks (409), blank values (400), refresh-token invalidation, cascade delete |
| 2 | `controllers/UserControllerTest` | `UserController` | 6–9 | GET/PUT/DELETE `/users/me`, PUT `/users/me/password`, empty payload |
| 2 | `records/UserRequestValidationTest` | `UserUpdateRecord`, `UserPasswordRecord` | 7, 8 | **EP + BVA** |
| 3 | `service/DocumentServiceTest` | `DocumentService` (+ `GlobalExceptionHandler` 413 / 422) | 10, 11, 13, 14 | Extension + MIME **EP**, user isolation (404), cascading vector delete |
| 3 | `utils/ProcessSingleFileUtilTest` | `ProcessSingleFileUtil` | 11 | **Real Tika reader** on .txt / .docx / .pdf, metadata tagging, 422, temp-file cleanup |
| 3 | `controllers/DocumentControllerTest` | `DocumentController` | 10, 12, 13, 14 | **BVA** file count 0/1/5/6, post-upload cache invalidation, pagination |

Coverage of the unit suite: **100% line and branch coverage** on every class listed above.

## Defects found (all fixed: see [deliverbals/defects-and-regression.md](deliverbals/defects-and-regression.md))

| ID | Req. | Test | Defect |
|---|---|---|---|
| D1 | 4, 9 | `CookieUtilsTest#clearCookies_mustMatchOriginalPath` | Logout and account deletion clear the cookies with `Path=/`, but they were set with `Path=/api/v1/` and `Path=/api/v1/auth/refresh`. Browsers only delete a cookie when the path matches, so **the auth cookies survive logout**. |
| D2 | 3 | `JwtServiceTest$RefreshTokenLifecycle#rotationWithinSameSecond_mustProduceNewToken` | Tokens contain only `sub`, `iat` and `exp`, with second precision and no `jti`. Two refreshes in the same second produce an **identical** token, so rotation does not invalidate the "old" token. |
| D3 | 10 | `DocumentServiceTest$Ingestion#emptyFile_mustBeRejected` | A 0-byte `.txt`, `.pdf` or `.docx` is **silently skipped** instead of rejected. The API answers 201 with "0 documents have been successfully uploaded". |
| D4 | 10, 11, 14 | `DocumentServiceTest$Ingestion#mixedBatch_mustValidateAllFilesFirst` | Validation is interleaved with async processing. In `[good.txt, bad.exe]`, `good.txt` is embedded into PgVector and then the request fails with 400. No DB row is saved, so the user is left with **orphan embeddings** they can never delete. |
| D5 | 11 | `ProcessSingleFileUtilTest#longText_isChunked` | The `TokenTextSplitter.Builder` in Spring AI 1.0.0-M6 has no field defaults, so `maxNumChunks = 0`. The split loop never runs and **the whole document becomes one chunk**. Fix: also call `.withMaxNumChunks(10000).withMinChunkLengthToEmbed(5).withKeepSeparator(true)`. |
| D6 | 1 | `AuthRequestValidationTest$Register#otherSpecialCharacters` | Req 1 asks for "a special character", but the regex only accepts `@#$%^&+=!_`. Passwords such as `Abcdef1*`, `Abcdef1-` and `Abcdef1?` are refused. |

## SUT change required to compile

The `main` branch did not compile. `SecurityConfig.java` had a stray `.` before `.build()` and was missing the
`CookieCsrfTokenRepository` import. Both were fixed with no change in behaviour, so that any test can run.
