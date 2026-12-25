# Group 4A Specification: Commit Diff Retrieval, Filtering & Budgeting

- **Phase:** Phase 1 (v1.0) — Group 4A
- **Status:** Draft *(for human review — not yet approved)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). No frontend, Flyway migrations, AI/Gemini calls, rate limiting, verifier, or REST endpoints.
- **Prerequisites / Baseline:** Group 1 Backend Foundation (`94f637d`), Group 2 GitHub Discovery & `GitHubClient` (`99efb32`), Group 3 Commit Ingestion & Persistence (`e816487`), Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Jackson 3.1.8, `project_context.md`.

---

## 1. Objective

Extend the backend's GitHub integration to retrieve single-commit diff payloads and transform them into a deterministic, filtered, prioritized, and budgeted diff model with explicit coverage and completeness metadata for Group 4B (Tier 0 deterministic analysis) and later Group 5 (Tier 1 AI summarization):

1. Extend `GitHubClient` and `RestClientGitHubClient` with `getCommit(owner, repo, sha, ifNoneMatch)` reusing existing retry, timeout/deadline, ETag/`304`, origin-validation, and error-mapping infrastructure.
2. Parse and validate GitHub single-commit responses (`sha`, `stats`, `files[]`), rejecting malformed upstream payloads without silently turning them into empty diffs.
3. Treat missing `patch` fields (binary or oversized files) as normal incomplete-file state, not errors.
4. Filter out lockfiles, generated files, binaries, and vendor content using explicit, conservative rules.
5. Classify and order remaining files: **migrations & config → source → tests → other**.
6. Enforce configured defaults (`DiffProperties.maxCharsPerFile = 4000`, `DiffProperties.maxInputTokens = 12000`) using deterministic token estimation `ceil(characterCount / 4.0)`.
7. Handle budget boundaries explicitly: truncate only within an individual file when needed to fit the per-file cap or remaining commit token budget, recording all truncation and omission explicitly.
8. Detect potential GitHub 300-file response truncation and compare per-file sums against aggregate commit `stats`.
9. Expose a stable, implementation-independent output contract for Group 4B.

### Explicit Non-Goals (Out of Scope)

- **No Tier 0 analysis:** No unified-diff `+`/`-`/context line parsing, comment/string-literal stripping, technology/concept detection, literal extraction, `tier0_json`, or commit-level confidence scoring (all belong to **Group 4B**).
- **No persistence or migrations:** No Flyway `V2`, `commit_analyses`, or `commit_verifications`.
- **No AI / Gemini integration, fallback bullets, deterministic verifier, or AI rate limiting.**
- **No Analyze REST controller endpoint or frontend changes.**
- **No Docker, Compose, CI/CD, or deployment changes.**
- **No new dependencies** in `backend/build.gradle`.
- **No shared request-level deadline redesign** on `GitHubClient` in Group 4A *(future compatibility note only — see §7C)*.

---

## 2. Target Package Layout

All Group 4A classes follow the existing layered layout under `backend/src/main/java/org/example/backend/`:

```text
org.example.backend/
├── model/
│   ├── dto/
│   │   └── internal/                               # Internal service-to-service records (not REST DTOs)
│   │       ├── BudgetedCommitDiff.java             # Stable Group 4A → Group 4B output contract
│   │       ├── BudgetedFileDiff.java               # Retained file diff content + truncation metadata
│   │       ├── ChangedFileInventoryItem.java       # Per-file classification, status & completeness
│   │       └── DiffCoverage.java                   # Commit-level counts, budget usage & completeness flags
│   └── enums/
│       ├── FileCategory.java                       # MIGRATION_OR_CONFIG | SOURCE | TEST | OTHER
│       └── FileDiffStatus.java                     # FULL | CAPPED | TRUNCATED_BY_BUDGET | OMITTED_BY_BUDGET | EXCLUDED | MISSING_PATCH
├── service/
│   ├── GitHubClient.java                           # Existing (extended: getCommit + commit-detail payload records)
│   ├── DiffBudgetingService.java                   # Pure deterministic filtering, sorting & budgeting interface
│   └── impl/
│       ├── RestClientGitHubClient.java             # Existing (extended: getCommit endpoint implementation)
│       └── DiffBudgetingServiceImpl.java           # Deterministic diff processor using DiffProperties
└── util/
    └── DiffFileClassifier.java                     # Pure explicit exclusion & priority-classification rules
```

Test files under `backend/src/test/java/org/example/backend/`:

```text
org.example.backend/
├── service/impl/
│   ├── RestClientGitHubClientTest.java             # Existing (extended: getCommit parsing, missing patch, malformed, 304, errors)
│   └── DiffBudgetingServiceImplTest.java           # Docker-free unit tests (budgeting, truncation, coverage, 300-file limit)
└── util/
    └── DiffFileClassifierTest.java                 # Docker-free unit tests (exclusions & priority categories)
```

*(Note: Package `model/dto/internal` separates internal pipeline contracts from public REST DTOs in `model/dto/response`; see §7B.)*

---

## 3. GitHub Commit-Detail Retrieval Contract

### 3.1 `GitHubClient` Extension *(Confirmed direction from Group 2 §5.2 & `project_context.md` §4)*

Add `getCommit` to `org.example.backend.service.GitHubClient` alongside a `default` convenience overload without `ifNoneMatch`:

```java
default GitHubResponse<GitHubCommitDetailResponse> getCommit(
        String owner,
        String repo,
        String sha
) {
    return getCommit(owner, repo, sha, null);
}

GitHubResponse<GitHubCommitDetailResponse> getCommit(
        String owner,
        String repo,
        String sha,
        String ifNoneMatch
);
```

Upstream payload records nested on `GitHubClient`:

```java
record GitHubCommitDetailResponse(
        String sha,
        GitHubCommitStats stats,
        List<GitHubCommitFile> files
) {}

record GitHubCommitStats(
        Integer total,
        Integer additions,
        Integer deletions
) {}

record GitHubCommitFile(
        String filename,
        String status,
        Integer additions,
        Integer deletions,
        Integer changes,
        String patch
) {}
```

### 3.2 `RestClientGitHubClient.getCommit(...)` Behavior

- **Endpoint:** `GET /repos/{owner}/{repo}/commits/{sha}` (URI template variables via `UriBuilder`, never string concatenation).
- **Responsibility split:** `GitHubClient` / `RestClientGitHubClient` handles HTTP retrieval, headers, retries, timeouts/deadline, origin validation, ETag/`304` transport, JSON deserialization, and HTTP error mapping. `DiffBudgetingService` handles semantic response validation, deterministic filtering, classification, and budgeting. No extra wrapper or orchestration service layer is introduced in Group 4A.
- **Reused infrastructure (unchanged):**
  - Authorization, `Accept`, `X-GitHub-Api-Version`, and `User-Agent` headers.
  - Bounded retries (`HttpProperties.maxRetries()`) on `429`, `502`, `503`, `504`, and rate-limit `403`.
  - `Retry-After` / `X-RateLimit-Reset` parsing with the `5s` individual retry wait cap.
  - Per-call deadline (`HttpProperties.analyzeTimeBudgetMs()`) and per-attempt `readTimeout` capping.
  - `If-None-Match` request header, `ETag` capture, and `304 Not Modified` → `GitHubResponse(null, etagOrInput, true, null)`.
  - Request and `Link`-header origin validation (`validateAllowedOrigin`).
  - Safe conversion of `null` response bodies, malformed JSON, and deserialization failures into `502 Bad Gateway` (`GITHUB_UPSTREAM_ERROR`).
- **ETag / `304 Not Modified` rule:**
  - `304 Not Modified` is **not** an empty commit diff and must **not** be passed to `DiffBudgetingService` as if it were an empty commit.
  - Callers may send `If-None-Match` and handle `304 Not Modified` **only** when a cached payload is available.
  - Without a cached payload, callers **must not** send `If-None-Match`.
  - Group 4A introduces **no** caching or persistence.
- **`409 Conflict` behavior:** Pass `emptyRepoOnConflict = false` to `executeGet(...)` (a single-commit lookup is not an empty-repository listing; `409` falls through to generic `4xx` → `502 GITHUB_UPSTREAM_ERROR`).
- **Commit SHA & response validation (must NOT silently become an empty diff):**
  - On `200 OK`, validate required structures in `GitHubCommitDetailResponse`:
    - `requestedSha` and returned `sha` must both be non-null, valid **40-character hexadecimal SHAs** (`^[0-9a-fA-F]{40}$`).
    - Returned `sha` must match `requestedSha` **case-insensitively**.
    - `stats` must be non-null, with non-null, non-negative `total`, `additions`, and `deletions`.
    - `files` must be non-null (an empty list `[]` is valid for an empty commit).
    - Every element in `files` must be non-null, with non-null/non-blank `filename`, and non-null/non-negative `additions`, `deletions`, and `changes`.
  - Violation of any required field — including an invalid or mismatched SHA — throws `GitHubApiException.upstreamError("GitHub API returned an invalid response")` (`502 GITHUB_UPSTREAM_ERROR`).
  - **`patch` is optional:** `null` or missing `patch` is valid and represents a binary/large/diff-omitted file (`FileDiffStatus.MISSING_PATCH`). Empty string `""` patch (if GitHub ever returns it) is also treated as no retained diff content (`MISSING_PATCH`).
  - **`status` is optional-safe:** if `status` is `null` or blank, normalize to `"unknown"` (do not fail the commit).

---

## 4. Diff Filtering, Classification & Priority Ordering

### 4.1 Explicit Exclusion Rules (`DiffFileClassifier`)

**Confirmed requirement (`project_context.md` §4):** Drop lockfiles, generated files, binaries, and vendored folders.

**Technical decision (conservative, explicit patterns — avoid broad arbitrary exclusions):**
Normalize path separators to `/` and match case-insensitively on the normalized relative path:

1. **Lockfiles (exact basenames only):**
   - `package-lock.json`, `npm-shrinkwrap.json`, `yarn.lock`, `pnpm-lock.yaml`, `bun.lock`, `bun.lockb`
   - `composer.lock`, `Cargo.lock`, `Gemfile.lock`, `poetry.lock`, `uv.lock`, `Pipfile.lock`, `go.sum`, `gradle.lockfile`
2. **Vendored folders (exact path segments only):**
   - Segments: `node_modules/`, `vendor/`, `bower_components/`, `third_party/`
3. **Generated / build-output folders (exact path segments only):**
   - Segments: `dist/`, `build/`, `target/`, `out/`, `.next/`, `.nuxt/`, `coverage/`, `__generated__/`, `generated/`
   - File patterns: `*.min.js`, `*.min.css`, `*.min.mjs`, `*.min.cjs`, `*.map`, `*.pb.go`, `*.g.dart`
   - Generated comment markers are **not** inspected in Group 4A (keeps classification purely path/extension-based without scanning file bodies).
4. **Binary file extensions (explicit common extensions only):**
   - Images/media: `.png`, `.jpg`, `.jpeg`, `.gif`, `.webp`, `.ico`, `.bmp`, `.tiff`, `.svgz`, `.mp3`, `.mp4`, `.wav`, `.avi`, `.mov`, `.webm`, `.pdf`
   - Fonts: `.woff`, `.woff2`, `.ttf`, `.otf`, `.eot`
   - Archives/compiled/native: `.zip`, `.tar`, `.gz`, `.bz2`, `.7z`, `.rar`, `.jar`, `.war`, `.ear`, `.class`, `.exe`, `.dll`, `.so`, `.dylib`, `.bin`, `.dat`, `.wasm`, `.pyc`, `.pyo`, `.o`, `.obj`, `.a`, `.lib`
   - Office/DB blobs: `.xlsx`, `.xls`, `.docx`, `.doc`, `.pptx`, `.ppt`, `.sqlite`, `.sqlite3`, `.db`

Excluded files are **still recorded** in the changed-file inventory with `FileDiffStatus.EXCLUDED` and counted in `excludedFileCount` so coverage metadata remains transparent.

### 4.2 File Classification & Priority Order

**Confirmed requirement (`project_context.md` §4):**
1. **`MIGRATION_OR_CONFIG`** — Migrations & configuration (highest priority)
2. **`SOURCE`** — Source code
3. **`TEST`** — Tests
4. **`OTHER`** — Other files (lowest priority)

**Conservative classification rules (evaluated independently of exclusions for every file):**

Exclusion status and `FileCategory` are determined independently for **every** file in `files[]` (including excluded files). All files are then sorted deterministically by `(FileCategory priority ascending, normalized filename ascending)`. During budgeting (§5.3), exclusion precedence is applied before missing-patch and budget handling.

1. **`MIGRATION_OR_CONFIG`:**
   - Migrations: path contains `/db/migration/` or starts with `db/migration/`, OR basename matches `V\d+__.*\.sql` or `R__.*\.sql` or `.*migration.*\.sql`.
   - Dependency / build / infra / app config:
     - Basenames: `pom.xml`, `build.gradle`, `build.gradle.kts`, `settings.gradle`, `settings.gradle.kts`, `gradle.properties`, `package.json`, `tsconfig.json`, `vite.config.js`, `vite.config.ts`, `Dockerfile`, `docker-compose.yml`, `docker-compose.yaml`, `compose.yml`, `compose.yaml`, `.env.example`
     - App config patterns: `application.properties`, `application.yml`, `application.yaml`, `application-*.properties`, `application-*.yml`, `application-*.yaml`, `bootstrap.properties`, `bootstrap.yml`, `bootstrap.yaml`
     - CI/workflow config: paths starting with `.github/workflows/`
     - General config extensions when not in test paths: `.properties`, `.yml`, `.yaml`, `.toml`, `.ini`
2. **`TEST`:** *(checked before `SOURCE` so test source files are classified as `TEST`, not `SOURCE`; do NOT match arbitrary directories named `test`)*
   - Path contains `/src/test/` or starts with `src/test/`
   - Path contains `/__tests__/` or starts with `__tests__/`
   - Path contains `/tests/` or starts with `tests/`
   - Basename matches: `*Test.java`, `*Tests.java`, `*IT.java`, `*Spec.java`, `*.test.{js,jsx,ts,tsx,mjs,cjs}`, `*.spec.{js,jsx,ts,tsx,mjs,cjs}`
3. **`SOURCE`:**
   - Common source extensions (including `.sql` outside migration directories): `.java`, `.kt`, `.groovy`, `.js`, `.jsx`, `.ts`, `.tsx`, `.mjs`, `.cjs`, `.vue`, `.svelte`, `.css`, `.scss`, `.html`, `.sql`, `.py`, `.go`, `.rs`, `.cs`, `.php`, `.rb`, `.c`, `.cpp`, `.h`, `.hpp`, `.sh`, `.ps1`
4. **`OTHER`:**
   - Everything else (e.g., `.md`, `.txt`, `.json` not matched above, `.xml` not matched above, license/docs files).

**Tie-breaking within the same priority category *(technical decision)*:**
Sort deterministically by normalized `filename` ascending (case-sensitive UTF-16/lexicographical order, `Comparator.naturalOrder()`). This ensures identical outputs regardless of upstream array ordering.

---

## 5. Deterministic Budgeting, Token Estimation & Truncation

### 5.1 Configured Defaults *(Confirmed — unchanged)*

Reuse existing `org.example.backend.config.DiffProperties`:
- `maxCharsPerFile`: default **`4000`** (`@Min(1)`)
- `maxInputTokens`: default **`12000`** (`@Min(1)`)

### 5.2 Token Estimator *(Confirmed formula)*

```java
public static int estimateTokens(int characterCount) {
    if (characterCount <= 0) {
        return 0;
    }
    return (int) Math.ceil(characterCount / 4.0);
}
```

- Pure, deterministic, zero external tokenizer dependencies.
- At `4,000` characters per file, `estimateTokens(4000) == 1000`.
- Inverse helper for remaining budget: `maxCharsForTokens(int remainingTokens) = remainingTokens * 4`. *(Note: for any `k >= 0`, `estimateTokens(k * 4) == k`, so a slice of length `<= remainingTokens * 4` is guaranteed not to exceed `remainingTokens`.)*

### 5.3 Service Interface & Exact Budgeting Algorithm

```java
public interface DiffBudgetingService {

    BudgetedCommitDiff budgetCommitDiff(
            String requestedSha,
            GitHubClient.GitHubCommitDetailResponse commitDetail
    );
}
```

Given `requestedSha` and `GitHubCommitDetailResponse`:

1. Validate `requestedSha` and `commitDetail` per §3.2 (40-char hex SHA, case-insensitive match, required `stats`/`files`/file fields; otherwise throw `502 GITHUB_UPSTREAM_ERROR`). If `commitDetail` is `null`, throw `GitHubApiException.upstreamError("GitHub API returned an invalid response")` — never throw an accidental `NullPointerException` or return an empty diff.
2. Initialize `remainingTokens = diffProperties.maxInputTokens()`, `usedTokens = 0`.
3. Determine exclusion status and `FileCategory` (`MIGRATION_OR_CONFIG`, `SOURCE`, `TEST`, `OTHER`) independently for **every** file in `files[]`, including excluded and missing-patch files, and compute `originalPatchChars = (patch == null || patch.isEmpty()) ? 0 : patch.length()`.
4. Sort **all** files deterministically by `(FileCategory priority ascending, normalized filename ascending)`. Both `fileInventory` and `retainedFiles` preserve this exact deterministic order.
5. For each file in that sorted order (applying exclusion precedence before missing-patch and budget handling):
   - If excluded by `DiffFileClassifier` → record in `fileInventory` as `EXCLUDED` (`originalPatchChars` = actual supplied patch length or `0` if null/empty; `retainedPatchChars = 0`, `estimatedTokens = 0`, `cappedByFileLimit = false`, `truncatedByBudget = false`).
   - Else if `patch == null || patch.isEmpty()` → record in `fileInventory` as `MISSING_PATCH` (`originalPatchChars = 0`, `retainedPatchChars = 0`, `estimatedTokens = 0`, `cappedByFileLimit = false`, `truncatedByBudget = false`).
   - Else if `remainingTokens <= 0`:
     - Do **not** include patch content.
     - Record in `fileInventory` as `OMITTED_BY_BUDGET` (`originalPatchChars = patch.length()`, `retainedPatchChars = 0`, `estimatedTokens = 0`, `cappedByFileLimit = false`, `truncatedByBudget = false`).
   - Else apply **per-file character cap** first, then **remaining commit token budget**:
     - `originalChars = patch.length()`
     - `perFileLimit = diffProperties.maxCharsPerFile()`
     - `cappedByFileLimit = originalChars > perFileLimit`
     - `cappedLength = Math.min(originalChars, perFileLimit)`
     - `budgetCharLimit = remainingTokens * 4`
     - `truncatedByBudget = cappedLength > budgetCharLimit`
     - `retainedLength = Math.min(cappedLength, budgetCharLimit)`
     - Slice using exact character boundary: `retainedPatch = patch.substring(0, retainedLength)`
     - `fileTokens = estimateTokens(retainedLength)`
     - Determine status:
       - If `truncatedByBudget` → `FileDiffStatus.TRUNCATED_BY_BUDGET` *(if `cappedByFileLimit` is also `true`, both boolean flags remain `true` on `BudgetedFileDiff` and `ChangedFileInventoryItem`)*.
       - Else if `cappedByFileLimit` → `FileDiffStatus.CAPPED`.
       - Else → `FileDiffStatus.FULL`.
     - Update `remainingTokens -= fileTokens`, `usedTokens += fileTokens`.
     - Append to `retainedFiles` and record in `fileInventory`.
6. **No silent truncation or omission:** Every single file from `files[]` appears exactly once in `fileInventory` (in deterministic category + filename order) with its `FileDiffStatus`, `originalPatchChars`, `retainedPatchChars`, `estimatedTokens`, `cappedByFileLimit`, and `truncatedByBudget`.

### 5.4 GitHub 300-File Response Limit & Aggregate Stats Check

GitHub's `GET /repos/{owner}/{repo}/commits/{sha}` endpoint caps `files[]` at **300 files**.

Compute on `DiffCoverage`:
- `sumFileAdditions = sum(file.additions for file in files)`
- `sumFileDeletions = sum(file.deletions for file in files)`
- `sumFileChanges = sum(file.changes for file in files)`
- `statsMismatchDetected = (sumFileAdditions != stats.additions) || (sumFileDeletions != stats.deletions) || (sumFileChanges != stats.total)`
- `fileListPossiblyTruncated = (files.size() >= 300)`

Whenever `fileListPossiblyTruncated` or `statsMismatchDetected` is `true`, the commit diff coverage MUST surface it explicitly so Group 4B and later UI/confidence layers never assume the file list is complete.

*(Do **not** reject a commit with `statsMismatchDetected == true` as a `502` error — it is completeness metadata, because GitHub itself omits files beyond 300 or reports aggregate differences.)*

---

## 6. Stable Output Contract for Group 4B

Group 4B must depend **only** on these Java `record`s and enums — never on `DiffBudgetingServiceImpl`, `DiffFileClassifier`, or `GitHubClient.GitHubCommitDetailResponse`:

```java
public enum FileCategory {
    MIGRATION_OR_CONFIG,
    SOURCE,
    TEST,
    OTHER
}

public enum FileDiffStatus {
    FULL,
    CAPPED,
    TRUNCATED_BY_BUDGET,
    OMITTED_BY_BUDGET,
    EXCLUDED,
    MISSING_PATCH
}

public record BudgetedCommitDiff(
        String sha,
        int totalAdditions,
        int totalDeletions,
        int totalChanges,
        List<BudgetedFileDiff> retainedFiles,          // Ordered by priority; ONLY files with retained patch content
        List<ChangedFileInventoryItem> fileInventory,    // ALL files in deterministic (category, filename) order
        DiffCoverage coverage
) {}

public record BudgetedFileDiff(
        String filename,
        String status,                                   // GitHub status (e.g. "added", "modified", "removed", "renamed", "unknown")
        FileCategory category,
        FileDiffStatus diffStatus,                       // FULL | CAPPED | TRUNCATED_BY_BUDGET
        int additions,
        int deletions,
        int changes,
        String retainedPatch,                            // Non-null, non-empty; ONLY content Group 4B may analyze
        int originalPatchChars,
        int retainedPatchChars,
        int estimatedTokens,
        boolean cappedByFileLimit,
        boolean truncatedByBudget
) {}

public record ChangedFileInventoryItem(
        String filename,
        String status,
        FileCategory category,
        FileDiffStatus diffStatus,                       // Any of the 6 FileDiffStatus values
        int additions,
        int deletions,
        int changes,
        int originalPatchChars,
        int retainedPatchChars,
        int estimatedTokens,
        boolean cappedByFileLimit,
        boolean truncatedByBudget
) {}

public record DiffCoverage(
        int totalChangedFiles,                           // files.size() from GitHub response
        int retainedFileCount,                           // FULL + CAPPED + TRUNCATED_BY_BUDGET
        int fullFileCount,
        int cappedFileCount,                             // CAPPED only (capped by per-file limit, fit in budget)
        int truncatedByBudgetFileCount,                  // TRUNCATED_BY_BUDGET (trimmed to fit remaining commit budget)
        int omittedByBudgetFileCount,                    // OMITTED_BY_BUDGET (remainingTokens == 0)
        int excludedFileCount,                           // EXCLUDED (lockfiles, generated, binary, vendor)
        int missingPatchFileCount,                       // MISSING_PATCH (null/empty patch from GitHub)
        int maxCharsPerFile,
        int maxInputTokens,
        int estimatedInputTokensUsed,
        boolean fileListPossiblyTruncated,               // files.size() >= 300
        boolean statsMismatchDetected,                   // sum(files.*) != stats.*
        String summaryLabel                              // e.g., "6 of 11 files analyzed"
) {}
```

### Contract Guarantees for Group 4B
1. **Strict input boundary:** Group 4B analyzes **only** `BudgetedCommitDiff.retainedFiles()` (and each file's `retainedPatch`). It must not access raw `GitHubCommitFile.patch` or attempt to analyze `EXCLUDED`, `MISSING_PATCH`, or `OMITTED_BY_BUDGET` patches.
2. **Inventory completeness:** `fileInventory.size() == coverage.totalChangedFiles()`, and `retainedFileCount + omittedByBudgetFileCount + excludedFileCount + missingPatchFileCount == totalChangedFiles`.
3. **Retained breakdown invariant:** `retainedFileCount == fullFileCount + cappedFileCount + truncatedByBudgetFileCount`.
4. **Budget invariant:** `estimatedInputTokensUsed <= maxInputTokens`, and for every `BudgetedFileDiff`, `retainedPatchChars <= maxCharsPerFile` and `retainedPatchChars <= originalPatchChars`.
5. **Summary label format:** `"{retainedFileCount} of {totalChangedFiles} files analyzed"` (matching the example in `project_context.md` §4).

---

## 7. Confirmed Requirements, Resolved Decisions & TBD Items

### A. Confirmed Requirements (from `project_context.md` & Approved Group 1–3 Specs)
- Drop lockfiles, generated files, binaries, and vendored folders.
- Priority order: migrations & config → source → tests → other.
- Defaults unchanged: `DiffProperties.maxCharsPerFile = 4000`, `DiffProperties.maxInputTokens = 12000`.
- Never blind-tail-truncate the whole diff; record omitted filenames and display diff coverage (e.g., `"6 of 11 files analyzed"`).
- Missing `patch` is a state, not an error.
- Reuse existing `GitHubClient` retry, timeout/deadline, ETag/`304`, origin validation, and safe error mapping.
- Token estimator: `ceil(characterCount / 4.0)`.
- Budget boundary: truncate only within an individual file to fit remaining budget, and record it explicitly.
- GitHub 300-file response limit must be flagged as potentially incomplete with aggregate stats comparison.
- Malformed upstream responses missing `sha`, `files`, or `stats` must **not** silently become an empty diff.

### B. Technical Decisions (Resolved for Group 4A)
1. **Validation & responsibility split:** `GitHubClient` / `RestClientGitHubClient` owns HTTP transport, headers, retries, timeouts/deadline, origin validation, ETag/`304`, JSON deserialization, and HTTP error mapping. `DiffBudgetingService.budgetCommitDiff(requestedSha, commitDetail)` owns semantic payload validation (including 40-char hex SHA check and case-insensitive match), deterministic filtering, classification, and budgeting — matching Group 2/3 service-layer validation style without extra service layers.
2. **Patch truncation boundary:** Use exact `patch.substring(0, retainedLength)` so truncation is 100% predictable and never drops an extra line unnecessarily.
3. **Package for internal records:** Use `org.example.backend.model.dto.internal` to keep internal pipeline contracts separate from public REST DTOs (`model/dto/response`).
4. **Additive coverage counts:** `cappedFileCount` counts **only** `CAPPED`, while `truncatedByBudgetFileCount` counts `TRUNCATED_BY_BUDGET` (including files that were *also* `cappedByFileLimit == true`), preserving `retainedFileCount == full + capped + truncatedByBudget`.

### C. Open Questions / TBD Items (Deferred — Do NOT Invent Rules in Group 4A)
- **"Key files" definition** (referenced in `project_context.md` §6 confidence `low`: "missing `patch` on key files") — **TBD** for Group 4B.
- **"Very thin diff" definition** (referenced in `project_context.md` §6 confidence `low`) — **TBD** for Group 4B.
- **Comment/string-literal stripping rules** by language/file type — **TBD** for Group 4B.
- **Literal extraction rules** (what counts as meaningful vs. noisy numbers for `tier0_json.literals`) — **TBD** for Group 4B.
- **Shared request-level `Instant deadline`** across chained GitHub + Gemini calls — **Deferred** to Group 5 (future compatibility note: `RestClientGitHubClient.executeGet(...)` currently computes its deadline per call; a future overload can accept `Instant deadline` without breaking Group 4A callers).

---

## 8. Testing Requirements

All Group 4A tests must be **Docker-free and MySQL-free** with **no new dependencies**, following existing conventions (`MockRestServiceServer` + `TestHarness` in `RestClientGitHubClientTest`; pure JUnit 5 + AssertJ for classifier and budgeting tests).

1. **`RestClientGitHubClientTest` (existing, extended):**
   - `getCommit` calls `GET /repos/{owner}/{repo}/commits/{sha}` with required headers and deserializes `sha`, `stats`, and `files[]` (including missing/`null` `patch`).
   - `If-None-Match` sends header and `304 Not Modified` returns `notModified == true` with `body == null`.
   - `409 Conflict` maps to `502 GITHUB_UPSTREAM_ERROR` (not empty-repo special case).
   - Malformed JSON / `null` `200 OK` body maps to `502 GITHUB_UPSTREAM_ERROR` with no raw body or token leakage.
   - Reuses existing retry/timeout/error paths (no duplicate full retry matrix needed — keep tests concise).
2. **`DiffFileClassifierTest` (new, parameterized):**
   - Drops lockfiles, vendored paths, generated paths/minified files, and binary extensions.
   - Does **not** falsely exclude normal source/config/test files (e.g., `src/main/java/LockService.java`, `src/main/resources/application.yaml`).
   - Classifies `MIGRATION_OR_CONFIG`, `SOURCE`, `TEST`, and `OTHER` accurately: test files under `src/test/` beat `.java` → `TEST`, arbitrary directories named `test` are **not** blanket-classified as `TEST`, and `.sql` outside migration directories is classified as `SOURCE`.
3. **`DiffBudgetingServiceImplTest` (new, Docker-free):**
   - **Malformed upstream payloads & SHA validation:** `null` `commitDetail`, invalid non-hex or wrong-length `sha`, mismatched returned `sha` vs. `requestedSha` (while accepting case-insensitive hex match), `null` `stats`, negative stats, `null` `files`, `null` file entry, blank `filename`, or negative file counts all throw `502 GITHUB_UPSTREAM_ERROR` (never throw `NullPointerException` or return an empty diff).
   - **Missing `patch` & patch metadata:** `null` or `""` patch recorded as `MISSING_PATCH` (`originalPatchChars == 0`, `retainedPatchChars == 0`), excluded from `retainedFiles`, counted in `missingPatchFileCount`, no error thrown; excluded file with a supplied patch preserves its actual `originalPatchChars` with `retainedPatchChars == 0`.
   - **Deterministic ordering:** verifies both `fileInventory` (including `EXCLUDED` and `MISSING_PATCH` files) and `retainedFiles` follow `MIGRATION_OR_CONFIG → SOURCE → TEST → OTHER` with lexicographical `filename` order within each category.
   - **Per-file cap (`4000` chars):** patch `> 4000` chars is capped to `4000`, marked `CAPPED` with `cappedByFileLimit = true`, `truncatedByBudget = false`, accurate `originalPatchChars`/`retainedPatchChars`/`estimatedTokens`.
   - **Token estimator:** verifies `ceil(charCount / 4.0)` boundary cases (`0 → 0`, `1 → 1`, `4 → 1`, `5 → 2`, `4000 → 1000`).
   - **Per-commit token budget (`12000` tokens) & partial-file truncation:**
     - When remaining budget is smaller than the next file's capped patch, trims that file to `remainingTokens * 4` chars, marks `TRUNCATED_BY_BUDGET` (`truncatedByBudget = true`), sets `estimatedInputTokensUsed == maxInputTokens`, and marks subsequent files `OMITTED_BY_BUDGET`.
     - Verifies a file exceeding both `maxCharsPerFile` and remaining budget records **both** `cappedByFileLimit = true` and `truncatedByBudget = true`.
   - **Coverage invariants:** asserts `retained + omitted + excluded + missingPatch == totalChangedFiles`, `retained == full + capped + truncatedByBudget`, `summaryLabel == "X of Y files analyzed"`, and `retainedFiles` contains only non-empty patches.
   - **GitHub 300-file limit & stats mismatch:**
     - 300-file response sets `fileListPossiblyTruncated = true`.
     - Mismatched file sums vs. `stats` sets `statsMismatchDetected = true` without throwing.
     - Complete `< 300` file response with matching stats sets both flags `false`.

---

## 9. Acceptance Criteria

- [ ] `GitHubClient.getCommit(owner, repo, sha, ifNoneMatch)` (plus 3-arg default overload) reuses existing retry, timeout/deadline, ETag/`304`, origin validation, and safe error mapping (`409` is not treated as empty-repo; `304` is never treated as an empty diff and `If-None-Match` is sent only when a cached payload exists).
- [ ] `DiffBudgetingService.budgetCommitDiff(requestedSha, commitDetail)` enforces 40-char hex SHA validation and case-insensitive match, failing with `502 GITHUB_UPSTREAM_ERROR` on invalid/mismatched SHAs or missing `stats`, `files`, or required file fields.
- [ ] Missing/empty `patch` is handled as `MISSING_PATCH` (`originalPatchChars = 0`, `retainedPatchChars = 0`), excluded files with supplied patches preserve actual `originalPatchChars` with `retainedPatchChars = 0`.
- [ ] Explicit, conservative exclusion rules drop lockfiles, generated files, binaries, and vendor folders while recording them in `fileInventory` (without blanket-classifying arbitrary `test/` directories as `TEST`, and keeping non-migration `.sql` as `SOURCE`).
- [ ] Both `fileInventory` (including `EXCLUDED` and `MISSING_PATCH`) and `retainedFiles` follow deterministic order `MIGRATION_OR_CONFIG → SOURCE → TEST → OTHER`, then normalized `filename` ascending.
- [ ] Defaults remain `DiffProperties.maxCharsPerFile = 4000` and `DiffProperties.maxInputTokens = 12000`.
- [ ] Token estimation uses `ceil(characterCount / 4.0)`.
- [ ] Per-file capping and partial-file budget truncation are recorded explicitly with zero silent truncation/omission.
- [ ] 300-file responses set `fileListPossiblyTruncated = true`, and per-file vs. aggregate `stats` differences set `statsMismatchDetected = true`.
- [ ] Stable Group 4B contract (`BudgetedCommitDiff`, `BudgetedFileDiff`, `ChangedFileInventoryItem`, `DiffCoverage`, `FileCategory`, `FileDiffStatus`) exposes retained diff content only in `retainedFiles` and full coverage invariants.
- [ ] No Tier 0 detection, confidence scoring, Flyway `V2`, Gemini calls, rate limiting, REST controllers, frontend changes, or new dependencies are added.
- [ ] All tests run Docker-free and MySQL-free.
