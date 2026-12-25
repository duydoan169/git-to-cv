# Group 4A Implementation Plan: Commit Diff Retrieval, Filtering & Budgeting

- **Phase:** Phase 1 (v1.0) — Group 4A
- **Specification:** `docs/specs/group-4a-commit-diff-retrieval-budgeting.md` *(Approved)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). No frontend, Flyway migrations, Gemini/AI calls, rate limiting, verifier, or REST endpoints.
- **Stack Baseline:** Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Jackson 3.1.8, Gradle wrapper 9.9.4.

---

## 1. Execution Rules & Boundaries

- Run all Gradle commands from `backend/` (`.\gradlew.bat ...` on Windows PowerShell).
- **All Group 4A tests must be Docker-free and MySQL-free** (no Testcontainers needed).
- **Do not add dependencies** to `backend/build.gradle`.
- **Keep responsibility split strict:**
  - `GitHubClient` / `RestClientGitHubClient` handles HTTP transport, headers, retries, timeouts/deadline, origin validation, ETag/`304`, JSON deserialization, and HTTP error mapping.
  - `DiffBudgetingService` / `DiffBudgetingServiceImpl` handles semantic payload validation (including `null` `commitDetail` and strict 40-char hex SHA check/match), deterministic filtering, classification, and budgeting.
- **No Tier 0 analysis, confidence scoring, Flyway `V2`, Gemini integration, fallback bullets, deterministic verifier, AI rate limiting, or REST controllers.**
- **Do not modify** `DiffProperties` (defaults remain `maxCharsPerFile = 4000`, `maxInputTokens = 12000`), `application.yaml`, `frontend/`, or Group 1–3 docs/code outside the narrowly scoped `GitHubClient`, `RestClientGitHubClient`, and `RestClientGitHubClientTest` updates.
- **Do not create** extra abstractions, wrapper services, or redundant test classes.
- **Do not read or commit** `.env`.

---

## 2. Task Dependency Overview

```text
Task 1 (Internal Enums & Output Contract Records)                  [independent]
Task 2 (GitHubClient.getCommit + RestClientGitHubClient + Tests)   [independent]
         │
         ▼ (after Task 1)
Task 3 (DiffFileClassifier + Parameterized Unit Tests)
         │
         ▼ (after Tasks 1, 2, 3)
Task 4 (DiffBudgetingService + Impl + Unit Tests)
         │
         ▼ (after Tasks 1–4)
Task 5 (Full Docker-Free Verification & Diff Hygiene Audit)
```

Tasks **1** and **2** may run independently or in parallel. Task **3** starts only after Task **1** is complete. Task **4** starts only after Tasks **1–3** are complete.

---

## 3. Ordered Implementation Tasks

### Task 1: Internal Enums & Group 4B Output Contract Records
- **Depends on:** None
- **Can run in parallel with:** Task 2
- **Files to create:**
  - `backend/src/main/java/org/example/backend/model/enums/FileCategory.java`
  - `backend/src/main/java/org/example/backend/model/enums/FileDiffStatus.java`
  - `backend/src/main/java/org/example/backend/model/dto/internal/BudgetedCommitDiff.java`
  - `backend/src/main/java/org/example/backend/model/dto/internal/BudgetedFileDiff.java`
  - `backend/src/main/java/org/example/backend/model/dto/internal/ChangedFileInventoryItem.java`
  - `backend/src/main/java/org/example/backend/model/dto/internal/DiffCoverage.java`
- **Changes:**
  1. Create `FileCategory` enum in priority order: `MIGRATION_OR_CONFIG`, `SOURCE`, `TEST`, `OTHER`.
  2. Create `FileDiffStatus` enum: `FULL`, `CAPPED`, `TRUNCATED_BY_BUDGET`, `OMITTED_BY_BUDGET`, `EXCLUDED`, `MISSING_PATCH`.
  3. Create Java `record`s matching Spec §6 exactly (single `fileInventory` field on `BudgetedCommitDiff`, additive `DiffCoverage` counts, `retainedPatch` only on `BudgetedFileDiff`).
  4. Use existing layered package layout (`model/dto/internal` separates internal pipeline contracts from public REST DTOs in `model/dto/response`).
- **Verification (Docker-free):**
  ```powershell
  .\gradlew.bat compileJava --no-daemon
  ```
- **Expected Result / Completion Criteria:**
  - All 6 types compile cleanly with Java 21 and match Spec §6 field names, types, and nullability intent verbatim.

---

### Task 2: `GitHubClient.getCommit(...)` & `RestClientGitHubClient` Extension
- **Depends on:** None
- **Can run in parallel with:** Task 1
- **Files to modify:**
  - `backend/src/main/java/org/example/backend/service/GitHubClient.java`
  - `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java`
  - `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java`
- **Changes:**
  1. Add nested records on `GitHubClient`:
     - `GitHubCommitDetailResponse(String sha, GitHubCommitStats stats, List<GitHubCommitFile> files)`
     - `GitHubCommitStats(Integer total, Integer additions, Integer deletions)`
     - `GitHubCommitFile(String filename, String status, Integer additions, Integer deletions, Integer changes, String patch)`
  2. Add 3-arg `default` overload `getCommit(String owner, String repo, String sha)` delegating to 4-arg `getCommit(String owner, String repo, String sha, String ifNoneMatch)`.
  3. In `RestClientGitHubClient`:
     - Add `COMMIT_DETAIL_TYPE = new ParameterizedTypeReference<GitHubCommitDetailResponse>() {}`.
     - Implement `getCommit(...)` using existing `executeGet(...)` with `uriBuilder.path("/repos/{owner}/{repo}/commits/{sha}").build(owner, repo, sha)` and `emptyRepoOnConflict = false`.
     - Keep all existing headers, retries, `Retry-After`/`X-RateLimit-Reset`, deadline, `If-None-Match`/`ETag`/`304`, origin validation, and safe error-mapping logic untouched.
     - Do **not** add semantic SHA/stats/files validation here (owned by `DiffBudgetingService`).
     - Do **not** introduce a shared request-level deadline overload (deferred to Group 5).
  4. Extend `RestClientGitHubClientTest` reusing the existing `TestHarness` helper (`MockRestServiceServer.bindTo(builder).build()`), keeping tests concise (no duplicate full retry matrix):
     - `getCommit` calls `GET /repos/{owner}/{repo}/commits/{sha}` with required headers and deserializes `sha`, `stats`, and `files[]` including missing/`null` `patch`.
     - `If-None-Match` sends the header and `304 Not Modified` returns `notModified == true`, `body == null`, and preserved `etag`.
     - `409 Conflict` maps to `502 GITHUB_UPSTREAM_ERROR` (not `GITHUB_EMPTY_REPOSITORY`).
     - Malformed JSON / empty `200 OK` body maps to `502 GITHUB_UPSTREAM_ERROR` without leaking raw body or `TEST_TOKEN`.
- **Verification (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*RestClientGitHubClientTest" --no-daemon
  ```
- **Expected Result / Completion Criteria:**
  - All existing and new `RestClientGitHubClientTest` tests pass without Docker. Existing Group 2/3 `GitHubClient` methods remain unaffected.

---

### Task 3: `DiffFileClassifier` & Parameterized Unit Tests
- **Depends on:** Task 1
- **Files to create:**
  - `backend/src/main/java/org/example/backend/util/DiffFileClassifier.java`
  - `backend/src/test/java/org/example/backend/util/DiffFileClassifierTest.java`
- **Changes:**
  1. Create final utility class `DiffFileClassifier` with pure, stateless static helpers:
     - `normalizePath(String filename)` — converts `\` to `/` for classification and deterministic sorting only. Do **not** alter the original GitHub `filename` stored in output records.
     - `isExcluded(String normalizedPath)` — exact lockfile basenames, exact vendor/generated path segments, explicit generated/minified patterns, and explicit binary extensions per Spec §4.1 (do **not** inspect file bodies for generated comment markers).
     - `classify(String normalizedPath)` — determines `FileCategory` (`MIGRATION_OR_CONFIG`, `TEST`, `SOURCE`, `OTHER`) **independently** of exclusion status per Spec §4.2:
       - `MIGRATION_OR_CONFIG` first (migrations, dependency/build/infra/app config, `.github/workflows/`, general config extensions when not in test paths).
       - `TEST` before `SOURCE` (conventional paths `src/test/`, `__tests__/`, `tests/`, and recognized test filename patterns — **never** blanket-match arbitrary `test/` directories).
       - `SOURCE` (common source extensions including `.sql` outside migration directories).
       - `OTHER` (everything else, including unmatched `.json` and `.xml`).
     - Note on general config extensions (`.properties`, `.yml`, `.yaml`, `.toml`, `.ini`): skip `MIGRATION_OR_CONFIG` match when the file is inside a recognized test path so test fixtures fall into `TEST` as specified in §4.2.
  2. Write concise parameterized `DiffFileClassifierTest`:
     - Excludes representative lockfiles, vendored folders, generated folders/minified/source-map files, and binary extensions.
     - Does **not** falsely exclude normal files (e.g., `src/main/java/LockService.java`, `src/main/resources/application.yaml`, `src/main/java/com/app/VendorClient.java`).
     - Verifies `MIGRATION_OR_CONFIG`, `SOURCE`, `TEST`, and `OTHER` classification, including:
       - `src/test/java/UserServiceTest.java` → `TEST` (beats `.java`).
       - `src/test/resources/application-test.yaml` → `TEST` (general config extension in test path).
       - `src/main/java/com/app/test/Helper.java` → `SOURCE` (arbitrary `test/` directory is **not** blanket-classified as `TEST`).
       - `db/queries/report.sql` → `SOURCE`, while `backend/src/main/resources/db/migration/V1__init.sql` → `MIGRATION_OR_CONFIG`.
       - `docs/sample.json` → `OTHER`, while `package.json` → `MIGRATION_OR_CONFIG`.
- **Verification (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*DiffFileClassifierTest" --no-daemon
  ```
- **Expected Result / Completion Criteria:**
  - All parameterized exclusion and classification cases pass cleanly with zero false positives on normal source/config/test files.

---

### Task 4: `DiffBudgetingService`, Implementation & Unit Tests
- **Depends on:** Tasks 1, 2, 3
- **Files to create:**
  - `backend/src/main/java/org/example/backend/service/DiffBudgetingService.java`
  - `backend/src/main/java/org/example/backend/service/impl/DiffBudgetingServiceImpl.java`
  - `backend/src/test/java/org/example/backend/service/impl/DiffBudgetingServiceImplTest.java`
- **Changes:**
  1. Create `DiffBudgetingService` interface with the single method specified in Spec §5.3:
     ```java
     BudgetedCommitDiff budgetCommitDiff(
             String requestedSha,
             GitHubClient.GitHubCommitDetailResponse commitDetail
     );
     ```
  2. Implement `DiffBudgetingServiceImpl` (`@Service`, injecting `DiffProperties`):
     - **Strict validation (throws `GitHubApiException.upstreamError("GitHub API returned an invalid response")`, i.e., `502 GITHUB_UPSTREAM_ERROR`):**
       - `commitDetail == null` (must **never** throw `NullPointerException` or return an empty diff).
       - `requestedSha` or `commitDetail.sha()` is `null` or does not match `^[0-9a-fA-F]{40}$`.
       - `!requestedSha.equalsIgnoreCase(commitDetail.sha())`.
       - `stats == null` or any of `total`, `additions`, `deletions` is `null` or `< 0`.
       - `files == null` (empty list `[]` is valid).
       - Any file entry is `null`, has `null`/blank `filename`, or has `null`/`< 0` `additions`, `deletions`, or `changes`.
     - **Normalization & independent classification:**
       - Normalize optional `status` (`null`/blank → `"unknown"`).
       - Normalize a copy via `DiffFileClassifier.normalizePath(filename)` for classification and deterministic sorting only; preserve the original GitHub `filename` in `BudgetedFileDiff` and `ChangedFileInventoryItem`.
       - Compute `excluded = DiffFileClassifier.isExcluded(normalizedPath)` and `category = DiffFileClassifier.classify(normalizedPath)` independently for **every** file (including excluded and missing-patch files).
       - Compute `originalPatchChars = (patch == null || patch.isEmpty()) ? 0 : patch.length()`.
     - **Deterministic sorting:**
       - Sort **all** files by `Comparator.comparing(FileEntry::category).thenComparing(FileEntry::normalizedPath)`.
       - Preserve this exact order in both `fileInventory` and `retainedFiles`.
     - **Token estimator:**
       - `static int estimateTokens(int characterCount)` returning `characterCount <= 0 ? 0 : (int) Math.ceil(characterCount / 4.0)`.
     - **Budgeting loop (exact Spec §5.3 steps 5–6):**
       - Exclusion precedence first: `EXCLUDED` (`originalPatchChars` = actual supplied length or `0` if null/empty; `retainedPatchChars = 0`, `estimatedTokens = 0`, both flags `false`).
       - Missing/empty patch next: `MISSING_PATCH` (`originalPatchChars = 0`, `retainedPatchChars = 0`, `estimatedTokens = 0`, both flags `false`).
       - `remainingTokens <= 0`: `OMITTED_BY_BUDGET` (`originalPatchChars = patch.length()`, `retainedPatchChars = 0`, `estimatedTokens = 0`, both flags `false`).
       - Otherwise cap by `diffProperties.maxCharsPerFile()`, then trim to `remainingTokens * 4` using exact `patch.substring(0, retainedLength)`:
         - Record both `cappedByFileLimit` and `truncatedByBudget` accurately.
         - Status precedence: `TRUNCATED_BY_BUDGET` (even when `cappedByFileLimit == true`), else `CAPPED`, else `FULL`.
         - Update `remainingTokens -= fileTokens`, `usedTokens += fileTokens`.
         - Append to `retainedFiles` and `fileInventory`.
     - **Aggregate stats & 300-file completeness check (Spec §5.4):**
       - Use `long` accumulators when summing `additions`, `deletions`, `changes` across `files` to avoid int overflow on huge commits.
       - `statsMismatchDetected = (sumAdditions != stats.additions()) || (sumDeletions != stats.deletions()) || (sumChanges != stats.total())`.
       - `fileListPossiblyTruncated = files.size() >= 300`.
       - Do **not** throw `502` on mismatch — surface as coverage metadata.
     - **Additive counts & summary label:**
       - `cappedFileCount` counts **only** `CAPPED`.
       - `truncatedByBudgetFileCount` counts `TRUNCATED_BY_BUDGET` (including files also capped by per-file limit).
       - `summaryLabel = retainedFileCount + " of " + totalChangedFiles + " files analyzed"`.
     - Return `BudgetedCommitDiff` with immutable lists (`List.copyOf(...)`).
  3. Write focused `DiffBudgetingServiceImplTest` (pure JUnit 5 + AssertJ, Docker-free):
     - **Null & malformed payloads / SHA validation (parameterized where concise):**
       - `null` `commitDetail` → `502 GITHUB_UPSTREAM_ERROR` (explicitly verifies no `NullPointerException`).
       - Invalid `requestedSha` or returned `sha` (null, blank, too short, too long, non-hex) → `502`.
       - Mismatched returned `sha` vs. `requestedSha` → `502`; matching case-insensitive hex → succeeds.
       - `null` `stats`, negative stats, `null` `files`, `null` file entry, blank `filename`, negative file counts → `502`.
       - Empty `files: []` with zero stats → valid empty `BudgetedCommitDiff` (`"0 of 0 files analyzed"`).
     - **Missing `patch` & patch metadata:** `null` and `""` patch → `MISSING_PATCH` (`originalPatchChars == 0`, `retainedPatchChars == 0`), excluded from `retainedFiles`, blank `status` normalized to `"unknown"`; excluded file with supplied patch keeps actual `originalPatchChars` and `retainedPatchChars == 0`.
     - **Deterministic ordering:** verifies both `fileInventory` (including `EXCLUDED` and `MISSING_PATCH`) and `retainedFiles` follow `MIGRATION_OR_CONFIG → SOURCE → TEST → OTHER`, then normalized `filename` ascending.
     - **Token estimator boundaries:** `0 → 0`, `1 → 1`, `4 → 1`, `5 → 2`, `4000 → 1000`.
     - **Per-file cap (`4000` chars):** patch `> 4000` chars → `CAPPED`, `cappedByFileLimit == true`, `truncatedByBudget == false`, exact `substring(0, 4000)`.
     - **Per-commit token budget (`12000` tokens) & partial-file truncation:**
       - Remaining budget smaller than next capped patch → trimmed to `remainingTokens * 4` chars, `TRUNCATED_BY_BUDGET`, `estimatedInputTokensUsed == maxInputTokens`, subsequent files `OMITTED_BY_BUDGET`.
       - File exceeding **both** `maxCharsPerFile` and remaining budget → `TRUNCATED_BY_BUDGET` with **both** `cappedByFileLimit == true` and `truncatedByBudget == true`, counted in `truncatedByBudgetFileCount` (not `cappedFileCount`).
     - **Coverage invariants:** asserts `retained + omitted + excluded + missingPatch == totalChangedFiles`, `retained == full + capped + truncatedByBudget`, `estimatedInputTokensUsed <= maxInputTokens`, `retainedPatchChars <= maxCharsPerFile`, and `summaryLabel == "X of Y files analyzed"`.
     - **GitHub 300-file limit & stats mismatch:**
       - 300-file response → `fileListPossiblyTruncated == true`.
       - Mismatched file sums vs. `stats` → `statsMismatchDetected == true` without throwing.
       - `< 300` files with matching sums → both flags `false`.
- **Verification (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*DiffBudgetingServiceImplTest" --no-daemon
  ```
- **Expected Result / Completion Criteria:**
  - All validation, ordering, budgeting, truncation, invariant, and 300-file/stats-mismatch tests pass without Docker.

---

### Task 5: Full Docker-Free Regression Run & Diff Hygiene Check
- **Depends on:** Tasks 1–4
- **Files modified:** None
- **Verification Commands:**
  1. Run all Group 4A tests together:
     ```powershell
     .\gradlew.bat test --tests "*RestClientGitHubClientTest" --tests "*DiffFileClassifierTest" --tests "*DiffBudgetingServiceImplTest" --no-daemon
     ```
  2. Run full Docker-free regression suite (excluding only the two Testcontainers tests `BackendApplicationTests` and `CommitPersistenceIntegrationTest`):
     ```powershell
     .\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --tests "*CorsConfigTest" --tests "*OpenApiConfigTest" --tests "*OpenApiEndpointsTest" --tests "*ErrorResponseSerializationTest" --tests "*GlobalExceptionHandlerTest" --tests "*GitHubUrlParserTest" --tests "*GitHubLinkHeaderParserTest" --tests "*RestClientGitHubClientTest" --tests "*GitHubDiscoveryServiceImplTest" --tests "*GitHubControllerTest" --tests "*CommitTimelineServiceImplTest" --tests "*CommitTimelineControllerTest" --tests "*DiffFileClassifierTest" --tests "*DiffBudgetingServiceImplTest" --no-daemon
     ```
  3. **Diff hygiene audit:**
     - Confirm zero `ghp_`, `github_pat_`, or token/email logging added in `backend/src`.
     - Confirm `backend/build.gradle`, `application.yaml`, `DiffProperties.java`, `frontend/`, and Group 1–3 docs remain untouched.
     - Confirm `git status --short` contains only expected Group 4A files (plus approved spec/plan).
- **Expected Result / Completion Criteria:**
  - All Docker-free tests pass with zero new dependencies and clean scope boundaries.

---

## 4. Complete Expected File Change List (During Implementation)

### Created — Production
- `backend/src/main/java/org/example/backend/model/enums/FileCategory.java`
- `backend/src/main/java/org/example/backend/model/enums/FileDiffStatus.java`
- `backend/src/main/java/org/example/backend/model/dto/internal/BudgetedCommitDiff.java`
- `backend/src/main/java/org/example/backend/model/dto/internal/BudgetedFileDiff.java`
- `backend/src/main/java/org/example/backend/model/dto/internal/ChangedFileInventoryItem.java`
- `backend/src/main/java/org/example/backend/model/dto/internal/DiffCoverage.java`
- `backend/src/main/java/org/example/backend/util/DiffFileClassifier.java`
- `backend/src/main/java/org/example/backend/service/DiffBudgetingService.java`
- `backend/src/main/java/org/example/backend/service/impl/DiffBudgetingServiceImpl.java`

### Created — Tests
- `backend/src/test/java/org/example/backend/util/DiffFileClassifierTest.java`
- `backend/src/test/java/org/example/backend/service/impl/DiffBudgetingServiceImplTest.java`

### Modified
- `backend/src/main/java/org/example/backend/service/GitHubClient.java` *(`getCommit` overloads + nested commit-detail records)*
- `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java` *(`getCommit` HTTP implementation)*
- `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java` *(`getCommit`, `304`, `409`, malformed/empty body tests)*

*(No changes to `backend/build.gradle`, `application.yaml`, `DiffProperties.java`, Flyway migrations, REST controllers, `frontend/`, or Group 1–3 docs.)*

---

## 5. Minor Implementation Notes / Assumptions

1. **Path normalization:** `DiffFileClassifier.normalizePath` converts `\` to `/` on a normalized copy used solely for classification and deterministic sorting. `BudgetedFileDiff.filename` and `ChangedFileInventoryItem.filename` preserve the original GitHub `filename` unchanged.
2. **`long` summation for `statsMismatchDetected`:** Prevents integer overflow when summing `additions`/`deletions`/`changes` across large commits.
3. **Config extensions in test paths:** Because Spec §4.2 states `.properties`, `.yml`, `.yaml`, `.toml`, `.ini` apply "when not in test paths", `DiffFileClassifier.classify(...)` evaluates the test-path check before matching general config extensions (while keeping explicit build/CI/migration filenames in `MIGRATION_OR_CONFIG`).
4. **No `OpenApiEndpointsTest` update required:** Group 4A adds no `@RestController` beans, so `OpenApiEndpointsTest` stays untouched.
