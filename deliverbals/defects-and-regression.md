# Defects & Regression Evidence

**Supporting Raw Logs:**
- Pre-fix failing reproduction: [evidence/defect-reproduction-initial.txt](evidence/defect-reproduction-initial.txt)
- Post-fix confirmation (10/10 passed): [evidence/defect-fix-confirmation.txt](evidence/defect-fix-confirmation.txt)
- Full regression suite (archived pre-PR #5 run: 408/408 passed; current repo has 420 tests across 30 classes after PR #5): [evidence/regression-test-run.log](evidence/regression-test-run.log)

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
| **D9** | 17 | Medium | `ConversationService#getMessagesForConversation` | **Open** | Nonexistent / unowned conversation returns `200 []` instead of `404`. **Also reproduced by the black-box suite** (`test_conversation_crud_and_cross_user_isolation`, [log](evidence/blackbox/pytest-run.log)) |
| **D10** | 17 | Medium | `ChatMessageRepository#findByConversationIdAndUserIdAndCreatedAtBefore` | **Open** | Strict `createdAt < :before` without secondary `id` tie-breaker can drop co-timestamped boundary rows |
| **D11** | 17 | Low | `ChatMessageRepository#findMessages` | **Open** | Unused query method takes `LocalDateTime` for an `Instant` column |
| **D12** | 18 | Low | `ConversationService#deleteMessage` | **Open** | Unused `idsToDelete` list; swallows PgVector exceptions via `System.out.println(e)` |
| **D13** | 17, 25 | Low | `GlobalExceptionHandler#handleMethodArgumentTypeMismatchException` | **Open** | Malformed query parameters return `404` instead of `400` |
| **D14** | 14 | Low | `DocumentController#deleteMyDocument` | **Open** | Dead local `response` map built then discarded (SpotBugs `DLS_DEAD_LOCAL_STORE`, PMD `UnusedLocalVariable`) |
| **D15** | 11 | Low | `ProcessSingleFileUtil#processSingleFile` | **Open** | Return value of `tempFile.delete()` ignored, so failed temp-file cleanup is silent (SpotBugs `RV_RETURN_VALUE_IGNORED_BAD_PRACTICE`) |
| **D16** | 5, 25 | Medium | `GlobalExceptionHandler` (no `MissingServletRequestParameterException` handler) | **Open** | `POST /auth/reset-password` without the required `token` query parameter returns **`500`** instead of `400`. Found by black-box test `test_reset_password_missing_token_param_returns_400` |
| **D17** | 10, 25 | Medium | `GlobalExceptionHandler` (no `MissingServletRequestPartException` handler) | **Open** | `POST /documents` without the `files` multipart part returns **`500`** instead of `400`. Found by black-box test `test_upload_zero_files_missing_part_returns_400`. Same root cause as D16: missing request input falls through to the generic `500` handler |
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

---

## 3. Regression Suite Summary

After promoting D1–D6 out of `@Tag("known-defect")` and completing Modules 5–6, the archived pre-PR #5 verification suite passed with zero failures:
- `./gradlew clean test jacocoTestReport --no-daemon` → **408 passed, 0 failed, 0 skipped** ([evidence/regression-test-run.log](evidence/regression-test-run.log))
- Breakdown by tag (pre-PR #5 log): `unit` (`362/362`), `repository` (`15/15`), `webmvc` (`19/19`), `integration` (`12/12`), `known-defect` (`0/0` open).
- Post-PR #5 (`cd613ad`) added 4 integration test classes (12 tests, `integration` tag total now `24`, grand total `420` tests across `30` concrete classes); see [../INTEGRATION_TEST_SPECIFICATION.md](../INTEGRATION_TEST_SPECIFICATION.md). Re-run `./gradlew clean test jacocoTestReport` with Docker to refresh the archived log.

## 4. Black-Box (System-Level) Findings

Own execution of the black-box `pytest` suite against a running server (`-m "not rag"`):
**78 passed, 4 failed, 16 deselected (RAG tests need a Gemini key)**. See the [log](evidence/blackbox/pytest-run.log) and [HTML report](evidence/blackbox/report.html).
GitHub Actions run [`50609462877`](https://github.com/totosborhany/Rag-Tag/actions/runs/50609462877) produced the same result.

| Failing test | Classification |
|---|---|
| `test_reset_password_missing_token_param_returns_400` (got `500`) | **SUT defect → D16** |
| `test_upload_zero_files_missing_part_returns_400` (got `500`) | **SUT defect → D17** |
| `test_conversation_crud_and_cross_user_isolation` (`/messages` got `200`) | **SUT defect, already registered as D9**, now reproduced independently at system level |
| `test_forgot_password_invalid_partitions[payload3-400]` (unknown email got `200`) | **Test-oracle error, not a defect.** The generic `200` for unknown emails is deliberate: it stops attackers from learning which emails are registered. It is verified by `AuthServiceTest` ("no account enumeration") and `AuthControllerTest#forgot_genericResponse`. The test's expected value should be `200`. |
