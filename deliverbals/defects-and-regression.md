# Defects & Regression Evidence

**Supporting Raw Logs:**
- Pre-fix failing reproduction: [evidence/defect-reproduction-initial.txt](evidence/defect-reproduction-initial.txt)
- Post-fix confirmation (10/10 passed): [evidence/defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt)
- Full regression suite (323/323 passed): [evidence/regression-test-run.log](evidence/regression-test-run.log)

---

## 1. Defect Register

| ID | Req. | Severity | Affected Class / Method | Status | Summary |
|---|---|---|---|---|---|
| **D1** | 4, 9 | High | `CookieUtils#clearAccessCookie`, `#clearRefreshCookie` | **Closed (Fixed & Confirmed)** | Clear auth cookies used `Path=/` instead of scoped creation paths |
| **D2** | 3 | Medium | `JwtService#buildToken` | **Closed (Fixed & Confirmed)** | Same-second refresh tokens were identical (missing `jti` claim) |
| **D3** | 10 | Medium | `DocumentService#ingestFile` | **Closed (Fixed & Confirmed)** | 0-byte supported files were silently skipped instead of rejected (`400`) |
| **D4** | 10, 11, 14 | High | `DocumentService#ingestFile` | **Closed (Fixed & Confirmed)** | Mixed valid/invalid batch embedded valid files into PgVector before failing |
| **D5** | 11 | High | `ProcessSingleFileUtil#processSingleFile` | **Closed (Fixed & Confirmed)** | `TokenTextSplitter.Builder` defaulted `maxNumChunks=0`, emitting 1 unsplit chunk |
| **D6** | 1, 5, 8 | Low | `RegisterRequest`, `ResetPasswordRecord`, `UserPasswordRecord` | **Closed (Fixed & Confirmed)** | Password regex rejected common special characters (`*`, `-`, `.`, `?`, `~`) |
| **D7** | 15 | High | `Conversation#getUserId` | **Open** | Infinite recursion (`return getUserId();`) throws `StackOverflowError` if invoked |
| **D8** | 15–18 | Medium | `ConversationRepository`, `ChatMessageRepository` | **Open** | Imports `io.lettuce.core.dynamic.annotation.Param` instead of Spring Data `@Param` |
| **D9** | 17 | Medium | `ConversationService#getMessagesForConversation` | **Open** | Nonexistent / unowned conversation returns `200 []` instead of `404` |
| **D10** | 17 | Medium | `ChatMessageRepository#findByConversationIdAndUserIdAndCreatedAtBefore` | **Open** | Strict `createdAt < :before` without secondary `id` tie-breaker can drop co-timestamped boundary rows |
| **D11** | 17 | Low | `ChatMessageRepository#findMessages` | **Open** | Unused query method takes `LocalDateTime` for an `Instant` column |
| **D12** | 18 | Low | `ConversationService#deleteMessage` | **Open** | Unused `idsToDelete` list; swallows PgVector exceptions via `System.out.println(e)` |
| **D13** | 17, 25 | Low | `GlobalExceptionHandler#handleMethodArgumentTypeMismatchException` | **Open** | Malformed query parameters return `404` instead of `400` |
| **D14** | 19, 25 | Medium | `SecurityConfig#securityFilterChain`, `JwtAuthenticationFilter` | **Open (Reproduced)** | SSE chat stream's async completion dispatch (`DispatcherType.ASYNC`) is rejected by Spring Security (`401` / *"response is already committed"*) because `ASYNC` is not permitted and the JWT `SecurityContext` is never saved for re-dispatch |
| **ENV-2** | All | Medium | `src/test/resources/application-test.properties` | **Fixed (Test Config)** | All 12 Spring-context tests failed on a clean checkout (`Could not resolve placeholder 'spring.ai.openai.base-url'`): they silently depended on the gitignored `src/main/resources/application.properties`. The test profile now defines every required key |
| **ENV-1** | 11 | Medium | Host Tika / `TesseractOCRParser` | **Mitigated (Test Config)** | Blank PDF failed with `TikaException` when host had `tesseract` without `eng` tessdata; excluded `TesseractOCRParser` in `src/test/resources/tika-config.xml` |

---

## 2. Full Defect Lifecycle Details (Fixed & Confirmed: D1–D6)

### D1 — Scoped Authentication Cookies Survive Logout / Account Deletion (Req 4, 9)
- **Failed Test:** `CookieUtilsTest#clearCookies_mustMatchOriginalPath`
- **Expected vs Actual (Pre-Fix):** Expected clear cookie paths `/api/v1/` and `/api/v1/auth/refresh` (matching `createAccessCookie`/`createRefreshCookie`). Actual failure: `AssertionFailedError: expected: "/api/v1/" but was: "/"`.
- **Root Cause:** `CookieUtils.java` hardcoded `.path("/")` in both `clear*` methods. Per RFC 6265, browsers only clear a cookie when name, domain, and path match.
- **Production Change:** Updated `clearAccessCookie()` to `.path("/api/v1/")` and `clearRefreshCookie()` to `.path("/api/v1/auth/refresh")` in [CookieUtils.java](../src/main/java/dev/totos/rag_hub/utils/CookieUtils.java#L31-L49).
- **Confirmation & Regression:** Passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); promoted out of `known-defect`; component regression (`CookieUtilsTest` 8, `AuthControllerTest` 19, `UserControllerTest` 8) and full suite (`323/323`) passed.

### D2 — Same-Second Refresh Token Rotation Produces Identical JWT (Req 3)
- **Failed Test:** `JwtServiceTest$RefreshTokenLifecycle#rotationWithinSameSecond_mustProduceNewToken`
- **Expected vs Actual (Pre-Fix):** Expected two refresh tokens minted within the same second for the same user to differ so rotation invalidates the previous token in Redis. In the isolated cold-JVM `defectTest` run, JJWT SPI initialization took ~1.8s and crossed a 1-second boundary (passing by coincidence), whereas code inspection of `JwtService#buildToken` confirmed only `sub`, `iat`, and `exp` (1-second Unix precision, no `jti`) were set—making any warm-JVM same-second rotation emit an identical token.
- **Root Cause:** Missing unique `jti` (JWT ID) claim in `JwtService#buildToken`.
- **Production Change:** Added `.id(UUID.randomUUID().toString())` in [JwtService.java](../src/main/java/dev/totos/rag_hub/service/JwtService.java#L45-L54).
- **Confirmation & Regression:** Passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); promoted out of `known-defect`; component regression (`JwtServiceTest` 21, `AuthControllerTest` 19, `JwtAuthenticationFilterTest` 21, `ConversationManagementIntegrationTest` 7) and full suite (`323/323`) passed.

### D3 — 0-Byte Document Uploads Silently Skipped Instead of Rejected (Req 10)
- **Failed Test:** `DocumentServiceTest$Ingestion#emptyFile_mustBeRejected`
- **Expected vs Actual (Pre-Fix):** Expected `ApiException` (`400 Bad Request`) per Req 10 (*"empty uploads ... are rejected"*). Actual failure: `AssertionError: Expecting code to raise a throwable.` (returned `[]` / `201 Created`).
- **Root Cause:** `DocumentService#ingestFile` used `if (!(file.isEmpty()))` to skip 0-byte files silently without throwing an error.
- **Production Change:** Added `if (file.isEmpty()) throw new ApiException("Empty file uploads are not allowed.", HttpStatus.BAD_REQUEST);` during pre-validation in [DocumentService.java](../src/main/java/dev/totos/rag_hub/service/DocumentService.java#L42-L50). *(Obsolete pre-fix placeholder test `emptyFile_isSkipped` was superseded by the promoted `emptyFile_mustBeRejected` test, which also verifies `processSingleFileUtil` is never called.)*
- **Confirmation & Regression:** Passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); component regression (`DocumentServiceTest` 25, `DocumentControllerTest` 15) and full suite (`323/323`) passed.

### D4 — Mixed Valid/Invalid Upload Batch Leaves Orphan PgVector Embeddings (Req 10, 11, 14)
- **Failed Test:** `DocumentServiceTest$Ingestion#mixedBatch_mustValidateAllFilesFirst`
- **Expected vs Actual (Pre-Fix):** Expected `[good.txt, bad.exe]` to fail with `400` before processing any file. Actual failure: `NeverWantedButInvoked: processSingleFileUtil.processSingleFile(...) invoked at DocumentService.java:51` on `good.txt` before `bad.exe` threw `400`.
- **Root Cause:** Validation and async embedding dispatch were interleaved in the same `for` loop.
- **Production Change:** Split [DocumentService.java](../src/main/java/dev/totos/rag_hub/service/DocumentService.java#L42-L63) `ingestFile` into Pass 1 (validate all files) and Pass 2 (create temp files and dispatch async processing only after the entire batch passes).
- **Confirmation & Regression:** Passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); promoted out of `known-defect`; `DocumentServiceTest` (25), `DocumentControllerTest` (15), and full suite (`323/323`) passed.

### D5 — `TokenTextSplitter` Emits Entire Document as One Unsplit Chunk (Req 11)
- **Failed Test:** `ProcessSingleFileUtilTest#longText_isChunked`
- **Expected vs Actual (Pre-Fix):** Expected a ~4,400-token `.txt` document to split into multiple chunks (`> 1`). Actual failure: `AssertionError: Expecting actual: 1 to be greater than: 1`.
- **Root Cause:** Spring AI `1.0.0-M6` `TokenTextSplitter.Builder` did not initialize primitive `int maxNumChunks` (defaulting to `0`), causing the chunking loop condition `numChunks < maxNumChunks` to exit immediately.
- **Production Change:** Configured `.withMinChunkLengthToEmbed(5).withMaxNumChunks(10000).withKeepSeparator(true)` on `TokenTextSplitter.builder()` in [ProcessSingleFileUtil.java](../src/main/java/dev/totos/rag_hub/utils/ProcessSingleFileUtil.java#L39-L45).
- **Confirmation & Regression:** Passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); promoted out of `known-defect`; all 15 `ProcessSingleFileUtilTest` cases (`.txt`/`.docx`/`.pdf`, metadata, full-text preservation, blank `422`, cleanup) and full suite (`323/323`) passed.

### D6 — Password Regex Rejects Standard Special Characters (Req 1, 5, 8)
- **Failed Test:** `AuthRequestValidationTest$Register#otherSpecialCharacters` (`*`, `-`, `.`, `?`, `~`)
- **Expected vs Actual (Pre-Fix):** Expected any standard special character to satisfy Req 1. Actual failure: 5/5 failed (`Expecting empty but was: ["password", "confirmPassword"]`).
- **Root Cause:** `@Pattern` regex hardcoded narrow whitelist `[@#$%^&+=!_]`.
- **Production Change:** Updated `@Pattern` lookahead to `(?=.*[^a-zA-Z0-9\\s])` consistently across [RegisterRequest.java](../src/main/java/dev/totos/rag_hub/records/RegisterRequest.java), [ResetPasswordRecord.java](../src/main/java/dev/totos/rag_hub/records/ResetPasswordRecord.java), and [UserPasswordRecord.java](../src/main/java/dev/totos/rag_hub/records/UserPasswordRecord.java).
- **Confirmation & Regression:** All 5 parameterized cases passed in [defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt); promoted out of `known-defect`; `AuthRequestValidationTest` (55), `UserRequestValidationTest` (21), and full suite (`323/323`) passed.

### D14 — SSE Chat Stream Completion Dispatch Rejected by Spring Security (Req 19, 25) — OPEN
- **Failing Test:** `ConversationControllerWebMvcTest$ChatAndCacheEndpoints#sendChatMessage_asyncCompletionDispatch_mustBeAuthorized` (`@Tag("known-defect")`)
- **Expected vs Actual:** Expected the async re-dispatch after the `Flux<ServerSentEvent>` completes to finish with `200`. Actual: `ServletException: Unable to handle the Spring Security Exception because the response is already committed` (and `401` when the response is not yet committed). Raw output: [evidence/defect-reproduction-D14.txt](evidence/defect-reproduction-D14.txt).
- **Why earlier suites missed it:** `RateLimitingAndErrorHandlingIntegrationTest` calls `ChatService` directly via `StepVerifier`; no test drove `POST /api/v1/conversations/{id}/messages` through the real security filter chain until the new WebMvc tests.
- **Root Cause:** `SecurityConfig` only permits `DispatcherType.ERROR`. `JwtAuthenticationFilter` extends `OncePerRequestFilter` (skips async dispatches by default) and sets `SecurityContextHolder` without saving to the `SecurityContextRepository`, so the `ASYNC` dispatch is anonymous and `AuthorizationFilter` denies it after the SSE body has been flushed.
- **Suggested Fix (not applied):** add `DispatcherType.ASYNC` to the `dispatcherTypeMatchers(...).permitAll()` rule (the original request was already authorized), or save the context via `RequestAttributeSecurityContextRepository`. Then promote the test out of `known-defect`.

---

## 3. Regression Suite Summary

After promoting D1–D6 out of `@Tag("known-defect")`, every Gradle verification task passed with zero failures:
- `./gradlew clean test jacocoTestReport --no-daemon` → **323 passed, 0 failed, 0 skipped** ([evidence/regression-test-run.log](evidence/regression-test-run.log))
- `./gradlew unitTest` (`281/281`), `./gradlew repositoryTest` (`15/15`), `./gradlew webMvcTest` (`19/19`), `./gradlew integrationTest` (`8/8`), `./gradlew defectTest` (`0/0` open known-defects).

### Modules 5–6 Regression Run (2026-12-20)
After adding the Module 5–6 suites, the ENV-2 test-profile fix, `EmailServiceTest`, `GeminiEmbeddingModelTest` and the SSE/cache WebMvc tests:
- `./gradlew clean test jacocoTestReport --no-daemon` → **397 passed, 0 failed, 0 skipped** ([evidence/regression-test-run-modules5-6.log](evidence/regression-test-run-modules5-6.log)); `340` unit + `15` repository + `30` WebMvc + `12` integration.
- `./gradlew defectTest` → `1` open known-defect (**D14**, failing as expected).
