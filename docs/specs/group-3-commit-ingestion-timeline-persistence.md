# Group 3 Specification: Commit Ingestion, Timeline & Persistence

- **Phase:** Phase 1 (v1.0) — Group 3
- **Status:** Draft *(for human review — not yet approved)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Prerequisites / Baseline:** Group 1 Backend Foundation (`94f637d`), Group 2 GitHub Repository Discovery & Author Selection (committed on `main`), Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Jackson 3.1.8, Flyway 12.11.0, MySQL 8.4, Testcontainers 2.0.5, `project_context.md`.

---

## 1. Objective

Implement persistent, idempotent, concurrency-safe ingestion of public GitHub repository metadata and commit history, and expose a synchronous timeline API returning the commits from the **current** branch scan:

1. Introduce Flyway migration `V1__create_repositories_and_commits.sql` creating **only** `repositories` and `commits` tables.
2. Add JPA entities and Spring Data repositories under the existing layered packages (`model/entities`, `repository`).
3. Extend `GitHubClient` minimally to capture `commit.author.date` (`committed_at`), `commit.message`, and an optional `author` query parameter for GitHub-linked author filtering (reusing Group 2's retry, timeout, deadline, origin-validation, and error-mapping infrastructure).
4. Add `@Max(100)` validation to `ScanProperties.timelineCommitLimit` (default `100`).
5. Implement synchronous commit-timeline scanning with atomic, concurrency-safe upserts for both `repositories` and `commits`.
6. Support optional author filtering:
   - GitHub-linked author (`authorLogin`) passed as `?author={login}` to GitHub's API (normal 100-commit single-page scan).
   - Unlinked Git author (`authorName`, commits with no linked `author.login`) filtered in memory using a separate scan capped at `ScanProperties.authorDiscoveryCommitLimit()` (up to 300 commits / 3 pages of 100) — never expanding the normal timeline scan.
7. Include merge commits (`parent_count > 1`) in the timeline response with `isSkipped: true`, alongside normal (`parent_count == 1`) and initial (`parent_count == 0`) commits.
8. Handle force pushes by preserving old cached commit rows in MySQL while returning **only** commits present in the current scan result.
9. Persist `author_email` internally in `commits`, while **never** exposing it in public API response DTOs.

### Explicit Non-Goals (Out of Scope)

- **No analysis or verification tables:** Do **not** create `commit_analyses` or `commit_verifications` tables (deferred to later groups).
- **No PR metadata fetching, commit diff fetching, Tier 0/1 analysis, AI calls, CV bullet generation, verifier, or rate limiter.**
- **No persistent ETag caching:** Defer `commits_etag` / DB-backed ETag storage (Group 2's `If-None-Match` plumbing in `GitHubClient` remains available untouched).
- **No Redis, background queues, async workers, or scheduled jobs.**
- **No frontend changes.**
- **No modifications to unrelated Group 1 or Group 2 behavior** (except adding `@Max(100)` to `ScanProperties.timelineCommitLimit`, extending `GitHubClient.GitHubCommit` / `listCommits` compatibly, and updating `OpenApiEndpointsTest` if required for the new controller's service dependency).

---

## 2. Target Package Layout

All Group 3 classes follow the existing layered layout under `backend/src/main/java/org/example/backend/`:

```text
org.example.backend/
├── config/
│   └── ScanProperties.java                       # Existing (updated: @Max(100) on timelineCommitLimit)
├── controller/
│   └── CommitTimelineController.java             # REST endpoint under /api/repositories/** (NO class-level @Validated)
├── model/
│   ├── dto/
│   │   ├── request/
│   │   │   └── ScanTimelineRequest.java          # Java record: optional authorLogin / authorName filter
│   │   └── response/
│   │       ├── CommitTimelineItemResponse.java   # Java record: timeline commit item (NO email exposed)
│   │       └── CommitTimelineResponse.java       # Java record: repo metadata + current scan commits
│   └── entities/
│       ├── RepositoryEntity.java                 # JPA entity mapped to `repositories`
│       └── CommitEntity.java                     # JPA entity mapped to `commits`
├── repository/
│   ├── RepositoryJpaRepository.java              # Spring Data JPA + atomic upsert support
│   └── CommitJpaRepository.java                  # Spring Data JPA + atomic upsert support
├── service/
│   ├── GitHubClient.java                         # Existing (extended: commit message/date + author filter overload)
│   ├── CommitTimelineService.java                # Timeline scan & persistence service interface
│   └── impl/
│       ├── RestClientGitHubClient.java           # Existing (extended: optional ?author= query param)
│       └── CommitTimelineServiceImpl.java        # Orchestrates resolution, scan, upsert, filtering & mapping
└── resources/db/migration/
    └── V1__create_repositories_and_commits.sql   # Flyway V1 schema (repositories + commits ONLY)
```

Test files under `backend/src/test/java/org/example/backend/`:

```text
org.example.backend/
├── config/
│   └── ConfigurationPropertiesValidationTest.java  # Existing (updated: timelineCommitLimit 1/100/0/101)
├── repository/
│   └── CommitPersistenceIntegrationTest.java       # Testcontainers MySQL 8.4: Flyway V1, constraints, atomic upsert, concurrency
├── service/impl/
│   ├── RestClientGitHubClientTest.java             # Existing (extended: ?author= param + message/date deserialization)
│   └── CommitTimelineServiceImplTest.java          # Docker-free unit tests (mocked GitHubClient + repositories)
└── controller/
    └── CommitTimelineControllerTest.java           # Docker-free @WebMvcTest slice tests
```

---

## 3. Database Schema (Flyway `V1__create_repositories_and_commits.sql`)

All timestamps are stored in UTC (`hibernate.jdbc.time_zone: UTC`). Use `InnoDB` and `utf8mb4` collation (MySQL 8.4 default).

### 3.1 `repositories`

Stores public GitHub repository metadata keyed externally by GitHub's stable numeric repository ID (`github_repo_id`) and internally by surrogate `id` (`BIGINT` PK, referenced by `commits.repository_id` and browser `localStorage` draft keys).

| Column | SQL Type | Null | Constraints / Notes |
| --- | --- | --- | --- |
| `id` | `BIGINT` | NOT NULL | `PRIMARY KEY AUTO_INCREMENT` (internal DB ID) |
| `github_repo_id` | `BIGINT` | NOT NULL | `UNIQUE KEY uk_repositories_github_repo_id` (stable numeric GitHub ID) |
| `owner` | `VARCHAR(39)` | NOT NULL | Canonical owner login from GitHub API |
| `name` | `VARCHAR(100)` | NOT NULL | Canonical repo name from GitHub API |
| `full_name` | `VARCHAR(140)` | NULL | `owner/repo` from GitHub API (nullable if absent) |
| `default_branch` | `VARCHAR(255)` | NULL | Actual `default_branch` from GitHub API (`NULL` if omitted/blank; never fabricated) |
| `html_url` | `VARCHAR(512)` | NULL | Repository web URL |
| `description` | `TEXT` | NULL | Repository description |
| `language` | `VARCHAR(100)` | NULL | Primary language |
| `is_fork` | `BOOLEAN` | NOT NULL | `DEFAULT FALSE` |
| `is_archived` | `BOOLEAN` | NOT NULL | `DEFAULT FALSE` |
| `github_updated_at` | `DATETIME(6)` | NULL | Upstream `updated_at` in UTC |
| `last_scanned_at` | `DATETIME(6)` | NULL | UTC timestamp of the most recent timeline scan |
| `created_at` | `DATETIME(6)` | NOT NULL | `DEFAULT CURRENT_TIMESTAMP(6)` (application sets explicit UTC timestamp on insert) |
| `updated_at` | `DATETIME(6)` | NOT NULL | `DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)` (application sets explicit UTC timestamp on insert/update) |

*(Re-scanning a renamed repository updates `owner`, `name`, `full_name`, and `default_branch` on the existing row matched by `github_repo_id`, keeping internal `id` stable.)*

### 3.2 `commits`

Stores immutable commit metadata keyed uniquely by `(repository_id, sha)`.

| Column | SQL Type | Null | Constraints / Notes |
| --- | --- | --- | --- |
| `id` | `BIGINT` | NOT NULL | `PRIMARY KEY AUTO_INCREMENT` |
| `repository_id` | `BIGINT` | NOT NULL | `FOREIGN KEY fk_commits_repository_id REFERENCES repositories(id)` |
| `sha` | `VARCHAR(40)` | NOT NULL | Full 40-char Git commit SHA |
| `author_login` | `VARCHAR(39)` | NULL | GitHub `author.login` (`NULL` for unlinked Git commits) |
| `author_name` | `MEDIUMTEXT` | NULL | Lossless normalized `commit.author.name` (`NULL` if absent/blank; no silent truncation) |
| `author_email` | `MEDIUMTEXT` | NULL | Lossless normalized `commit.author.email` (`NULL` if absent/blank; **internal only — never exposed in API DTOs**) |
| `committed_at` | `DATETIME(6)` | NULL | `commit.author.date` in UTC (`NULL` if absent or unparseable) |
| `message` | `MEDIUMTEXT` | NULL | Raw `commit.message` preserved verbatim without normalization or truncation (`NULL` if absent) |
| `parent_count` | `INT` | NOT NULL | `parents.size()` (`0` initial, `1` normal, `> 1` merge) |
| `is_skipped` | `BOOLEAN` | NOT NULL | `true` iff `parent_count > 1` (merge commit) |
| `created_at` | `DATETIME(6)` | NOT NULL | `DEFAULT CURRENT_TIMESTAMP(6)` (application sets explicit UTC timestamp on insert) |

- **Entity mapping & `ddl-auto: validate`:** Map `author_name`, `author_email`, and `message` explicitly with `columnDefinition = "MEDIUMTEXT"` on `CommitEntity` so Hibernate `ddl-auto: validate` matches the Flyway MySQL 8.4 `MEDIUMTEXT` columns without schema-type mismatch.
- **Timestamp consistency:** Flyway migration defines explicit MySQL `DATETIME(6)` UTC defaults, and JPA entities (`RepositoryEntity`, `CommitEntity`) explicitly assign UTC `Instant` timestamps on insert/update so both native SQL upserts and entity mappings stay consistent and pass Hibernate `ddl-auto: validate` against MySQL 8.4.
- **Unique constraint:** `UNIQUE KEY uk_commits_repository_sha (repository_id, sha)`
- **Index:** `INDEX idx_commits_repository_committed_at (repository_id, committed_at DESC)`

---

## 4. Functional Requirements

- **FR-1 (Validation cap on `ScanProperties.timelineCommitLimit`):**
  - Add `@Max(100)` alongside existing `@Min(1)` on `ScanProperties.timelineCommitLimit` (default remains `100`).
  - Values `1` and `100` are accepted; `0` and `101` are rejected by configuration validation.

- **FR-2 (Authoritative repository resolution & transaction boundaries):**
  - Perform **all** GitHub network requests (`getRepository` and `listCommits`) **outside** any database transaction so slow/retried HTTP calls never hold MySQL connections or locks.
  - Always resolve repository metadata server-side via `GitHubClient.getRepository(owner, repo)`.
  - Reuse Group 2's repository validation (`id > 0`, non-blank `name`, non-null `owner.login`, non-null `isPrivate`) and reject `private: true` with `404 GITHUB_RESOURCE_NOT_FOUND` and malformed payloads with `502 GITHUB_UPSTREAM_ERROR`.
  - Only **after** the upstream scan completes successfully (including empty-repository `409` and `null`/blank `default_branch` cases), open a single database transaction to atomically upsert the `repositories` row (setting `last_scanned_at = nowUtc` and `updated_at = nowUtc`) and all valid commits from the current scan.
  - A failed upstream request (e.g., `401`, `403`, `404`, `429`, `502`, `504`, malformed JSON) must **not** write to the database or update `last_scanned_at` as if the scan succeeded.
  - **Concurrency safety:** Concurrent scans of the same unpersisted repository must not fail with `500` on duplicate-key violations. Use MySQL native atomic `INSERT ... ON DUPLICATE KEY UPDATE` keyed by `github_repo_id` (re-selecting by `github_repo_id` within the same transaction to return the stable internal `id`).

- **FR-3 (Empty repository & missing/blank `default_branch`):**
  - If resolved `default_branch` is `null`/blank, persist/update the `repositories` row in a transaction (with `default_branch = NULL` and updated `last_scanned_at`) and return `200 OK` with an empty timeline (`commits: []`, `scannedCommits: 0`, `skippedMergeCommits: 0`, `truncated: false`). Do **not** call `listCommits`.
  - If `listCommits` returns `409 Conflict` (`GITHUB_EMPTY_REPOSITORY`), persist/update the `repositories` row in a transaction and return `200 OK` with an empty timeline.

- **FR-4 (Normal timeline scan — max 100 commits, single page):**
  - Applies when **no** unlinked `authorName` filter is active after normalizing blank values to `null` (i.e., unfiltered scan **or** GitHub-linked `authorLogin` filter).
  - Fetch **at most one page** with `per_page = ScanProperties.timelineCommitLimit()` (default `100`, max `100`) and `page = 1` on the actual `default_branch`.
  - If `authorLogin` is non-blank, pass `?author={authorLogin}` to `GET /repos/{owner}/{repo}/commits`.
  - Do **not** silently expand normal timeline scans to 300 commits.
  - `truncated = (response.nextPageUrl() != null)`.

- **FR-5 (Unlinked-author timeline scan — up to 300 commits, in-memory filter):**
  - Applies **only** when normalized `authorName` is non-null (and normalized `authorLogin` is `null`).
  - Normalize both `authorLogin` and `authorName` by treating blank strings as unset (`null`). Reject requests only when **both** remain non-null after normalization with `400 Bad Request` (`VALIDATION_ERROR`).
  - **Exact pagination algorithm** (`limit = ScanProperties.authorDiscoveryCommitLimit()`, default `300`, `@Min(1)` `@Max(300)`):
    1. Start with `page = 1`, `scannedCommits = 0`, `truncated = false`.
    2. While `scannedCommits < limit`:
       - Compute `remaining = limit - scannedCommits` and `pageSize = Math.min(100, remaining)` (so the client requests at most `remaining` commits when `limit` is not a multiple of `100`).
       - Call `listCommits(owner, repo, defaultBranch, null, page, pageSize, null)`.
       - If `pageCommits` is empty, stop (`truncated = false`).
       - Process `toProcess = Math.min(pageCommits.size(), remaining)` commits in GitHub's branch order, incrementing `scannedCommits` for each upstream commit inspected (valid or skipped as structurally malformed — see FR-6).
       - If `pageCommits.size() > remaining` (upstream returned more than requested `pageSize`), set `truncated = true` and stop.
       - If `scannedCommits == limit`, set `truncated = (response.nextPageUrl() != null)` and stop.
       - If `response.nextPageUrl() == null`, stop (`truncated = false`).
       - Increment `page`.
  - Never process more than `authorDiscoveryCommitLimit` upstream commits.
  - Filter in memory strictly to valid commits where **no linked GitHub login exists** (`author == null || author.login() == null || author.login().isBlank()`) **and** normalized `commit.author.name` is non-null and matches normalized `authorName` case-insensitively (trim + collapse consecutive whitespace). Commits whose author name is missing/null must **never** match an unlinked `authorName` filter. Never match a linked GitHub account's `author.login` or `commit.author.name` when filtering by unlinked `authorName`.

- **FR-6 (Merge commits, optional metadata & malformed commit rows):**
  - **Structural fields (required):** `sha` (non-blank, `<= 40` chars) and `parents` (non-null list). If a commit element in the page is `null`, has a missing/blank/`>40`-char `sha`, or has `null` `parents`, log a warning and skip it without fabricating `parentCount = 0` or inserting a broken row.
  - **Optional metadata (must not fail the scan):** Missing/null nested `commit` or `commit.author` objects become `NULL` for `author_name`, `author_email`, `committed_at`, and `message`.
  - **`committed_at` parsing:** Keep `commit.author.date` as the source of `committed_at`. Deserialize safely as `String` (or safe `Instant` deserializer) and parse to UTC `Instant`; if missing, blank, or unparseable, store `NULL` without failing the entire scan.
  - **`message` preservation:** Store raw `commit.message` verbatim (`NULL` if absent). Do **not** trim, normalize, or truncate it.
  - Compute `parentCount = commit.parents().size()` and `isSkipped = (parentCount > 1)`.
  - Include merge commits (`isSkipped: true`) in the timeline response alongside normal (`parentCount == 1`) and initial (`parentCount == 0`) commits — do **not** drop them.

- **FR-7 (Atomic, concurrency-safe commit upsert & force-push semantics):**
  - Persist all valid commits from the current scan (matching commits when an unlinked `authorName` filter is active, or all valid commits from the page for unfiltered/`authorLogin` scans) into `commits` within the same database transaction as the `repositories` upsert, using MySQL native atomic upsert (`INSERT INTO commits (...) VALUES (...) ON DUPLICATE KEY UPDATE sha = sha`) keyed by `(repository_id, sha)`. Commits are content-addressed and immutable, so existing rows are preserved without overwriting.
  - **Force pushes:** Do **not** delete old cached rows from `commits` that are no longer on the branch.
  - **Response scope:** Return **only** the commits returned by the current live scan (matching the active filter if any), in the branch order returned by GitHub. Do **not** query `SELECT * FROM commits WHERE repository_id = ?` and accidentally include stale post-force-push rows.

- **FR-8 (Privacy — `author_email` internal only):**
  - Persist normalized `commit.author.email` (trimmed, lowercased, blank → `NULL`, lossless `MEDIUMTEXT` with no silent truncation) into `commits.author_email`.
  - **Never** include `authorEmail` or `email` in `CommitTimelineItemResponse` or any other public API response DTO, and never log commit emails.

---

## 5. `GitHubClient` Minimal Extension

Extend Group 2's `GitHubClient` and `RestClientGitHubClient` compatibly (keeping all existing overloads working unchanged):

- Extend `GitHubClient.GitHubCommitDetail` to include `String message`:
  ```java
  record GitHubCommitDetail(GitHubCommitAuthor author, String message) {}
  ```
- Extend `GitHubClient.GitHubCommitAuthor` to include `String date` (parsed safely to UTC `Instant` in the service layer so an unparseable optional date stores `NULL` rather than failing the entire scan during Jackson deserialization):
  ```java
  record GitHubCommitAuthor(String name, String email, String date) {}
  ```
- Add an `author`-aware overload on `GitHubClient` (keeping the existing 5-arg and 6-arg methods as `default` delegates passing `author = null`):
  ```java
  GitHubResponse<List<GitHubCommit>> listCommits(
          String owner,
          String repo,
          String branch,
          String author,
          int page,
          int perPage,
          String ifNoneMatch
  );
  ```
- In `RestClientGitHubClient.listCommits(...)`, append `.queryParam("author", author)` only when `author != null && !author.isBlank()`. All existing headers, retry/backoff rules, `5s` wait cap, deadline enforcement (`504`), `409` empty-repo handling, origin checks, and Jackson 3 conversion rules remain unchanged.

---

## 6. API Endpoint & Contracts

All endpoints live under `/api/repositories` (covered by `CorsConfig`'s `/api/**` mapping) and follow the **no class-level `@Validated`** rule on `CommitTimelineController`.

All request and response DTOs are **Java `record`s**.

### 6.1 `POST /api/repositories/{owner}/{repo}/timeline/scan`

Synchronously resolves and upserts the public repository, fetches the current branch commit timeline (with optional author filter), atomically upserts valid commits into MySQL, and returns **only** the current scan result.

- **Path parameters** (reusing Group 2's `GitHubUrlParser` constants):
  - `owner` (`String`): `@NotBlank`, `@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)`, `@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)`
  - `repo` (`String`): `@NotBlank`, `@Size(max = GitHubUrlParser.REPO_MAX_LENGTH)`, `@Pattern(regexp = GitHubUrlParser.REPO_REGEX)`
- **Request body** (optional; empty body treated as unfiltered scan): `ScanTimelineRequest`

```java
public record ScanTimelineRequest(
    @Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)
    @Pattern(regexp = "^$|^\\s+$|" + GitHubUrlParser.USERNAME_OR_OWNER_REGEX)
    String authorLogin,
    @Size(max = 255)
    String authorName
) {}
```

- **Blank normalization & mutual exclusivity:** Blank/missing `authorLogin` and blank/missing `authorName` are both normalized to unset (`null`). Reject the request with `400 Bad Request` (`VALIDATION_ERROR`) only when **both** remain non-null after normalization.
- **Response (`200 OK`):** `CommitTimelineResponse`

```json
{
  "repositoryId": 42,
  "githubRepoId": 1296269,
  "owner": "octocat",
  "name": "Hello-World",
  "fullName": "octocat/Hello-World",
  "defaultBranch": "master",
  "htmlUrl": "https://github.com/octocat/Hello-World",
  "filterType": "GITHUB_ACCOUNT",
  "authorFilter": "octocat",
  "scannedCommits": 100,
  "skippedMergeCommits": 12,
  "truncated": true,
  "commits": [
    {
      "sha": "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d",
      "authorLogin": "octocat",
      "authorName": "The Octocat",
      "committedAt": "2026-12-20T08:15:30Z",
      "message": "Merge pull request #6 from Spaceghost/patch-1",
      "parentCount": 2,
      "isSkipped": true
    }
  ]
}
```

- **Response notes:**
  - `repositoryId` is the database's internal `repositories.id` (used consistently by the frontend for `localStorage` draft keys).
  - `githubRepoId` is GitHub's stable numeric repository ID.
  - `filterType` is `null` (unfiltered), `"GITHUB_ACCOUNT"`, or `"UNLINKED_GIT_AUTHOR"` (reusing `AuthorType`).
  - `scannedCommits` is the total number of upstream commits **inspected** during the current scan (including structurally skipped commits and, for unlinked-author scans, upstream commits that did not match `authorName`).
  - `skippedMergeCommits` is the number of merge commits (`isSkipped: true`) **included in the returned `commits` list**.
  - `commits` preserves GitHub's branch order and contains **only** matching valid commits from the current scan.
  - `CommitTimelineItemResponse` has **no** `authorEmail` / `email` field.

### 6.2 Error Handling

All errors reuse Group 1's `GlobalExceptionHandler` / `ErrorResponse` and Group 2's `GitHubApiException`:

| Condition | HTTP Status | `ErrorResponse.code` |
| --- | --- | --- |
| Invalid `owner`/`repo`/`authorLogin`/`authorName` | `400 Bad Request` | `VALIDATION_ERROR` |
| Both `authorLogin` and `authorName` supplied | `400 Bad Request` | `VALIDATION_ERROR` |
| Repository not found or `private: true` | `404 Not Found` | `GITHUB_RESOURCE_NOT_FOUND` |
| GitHub `401` | `502 Bad Gateway` | `GITHUB_AUTH_ERROR` |
| GitHub non-rate-limit `403` | `403 Forbidden` | `GITHUB_ACCESS_FORBIDDEN` |
| GitHub `429`/rate-limit `403` (wait `> 5s` or exhausted with time left) | `429 Too Many Requests` | `GITHUB_RATE_LIMITED` |
| Malformed payload / invalid JSON / other `5xx` | `502 Bad Gateway` | `GITHUB_UPSTREAM_ERROR` |
| Timeout / overall deadline exhausted | `504 Gateway Timeout` | `GITHUB_TIMEOUT` |
| Empty repository (`409`) or `null`/blank `default_branch` | `200 OK` | *(empty timeline returned; repo still upserted)* |

---

## 7. Testing Requirements

1. **Docker-free — `ConfigurationPropertiesValidationTest` (existing, updated):**
   - Verifies `ScanProperties.timelineCommitLimit` defaults to `100`, accepts `1` and `100`, and rejects `0` and `101`.
2. **Docker-free — `RestClientGitHubClientTest` (existing, updated):**
   - Verifies `listCommits` sends `?author={login}` only when `author` is non-blank.
   - Verifies `commit.message` and `commit.author.date` deserialize cleanly as raw strings (including when omitted/`null`).
3. **Docker-free — `CommitTimelineServiceImplTest` (unit, mocked `GitHubClient` & repositories):**
   - Unfiltered scan uses `timelineCommitLimit` (max `100`, single page) and sets `truncated` from `nextPageUrl`.
   - Linked `authorLogin` scan passes `author` to `GitHubClient.listCommits` and stays on 1 page of `timelineCommitLimit`.
   - Unlinked `authorName` scan uses `pageSize = Math.min(100, remaining)` up to `authorDiscoveryCommitLimit` (max 3 pages / 300 commits), filters strictly unlinked commits case-insensitively with normalized whitespace, never matches commits with missing/null author name, ignores linked commits even if their `commit.author.name` matches, and sets `scannedCommits` (all inspected upstream commits) vs. `skippedMergeCommits` (merge commits in returned list) accurately.
   - Normalizes blank `authorLogin` and blank `authorName` to unset (`null`); rejects only when **both** remain non-null with `400`.
   - Includes merge commits with `isSkipped: true` alongside initial (`0`) and normal (`1`) commits, preserving GitHub's branch order.
   - Preserves raw `commit.message` verbatim (no trimming/normalization/truncation) and stores `NULL` for missing/unparseable optional `commit.author.date`, missing/null `commit`, or missing/null `commit.author` without failing the scan.
   - Skips commits with invalid structural fields (`null` element, blank/`>40` `sha`, `null` `parents`) without fabricating `parentCount`.
   - Empty repository (`409`) and `null`/blank `default_branch` both upsert repository metadata and return an empty timeline (`default_branch` test verifies zero calls to `listCommits`).
   - Failed upstream request does **not** persist or update `last_scanned_at`.
   - Returns **only** commits from the current scan result (does not include stale cached rows left after a force push).
   - Verifies `private: true` → `404`, `private: null` → `502`.
4. **Docker-free — `CommitTimelineControllerTest` (`@WebMvcTest` with `@EnableConfigurationProperties(CorsProperties.class)`):**
   - Valid `POST /api/repositories/{owner}/{repo}/timeline/scan` with empty body, `authorLogin`, and `authorName` → `200 OK`.
   - Invalid `owner`/`repo`/`authorLogin` or conflicting filters → `400 VALIDATION_ERROR`.
   - Asserts serialized JSON contains **no** `"email"` or `"authorEmail"` key.
   - Maps `GitHubApiException` (`404`, `429`, `502`, `504`) to Group 1 `ErrorResponse`.
5. **Testcontainers MySQL 8.4 — `CommitPersistenceIntegrationTest`:**
   - Runs with `@ActiveProfiles("test")` + `@Import(TestcontainersConfig.class)` and verifies Flyway `V1` executes cleanly with Hibernate `ddl-auto: validate`.
   - Verifies `repositories` upsert creates once, updates mutable fields (including rename) on second scan, and preserves the internal `id`.
   - Verifies `commits` atomic upsert is idempotent (re-inserting same `(repository_id, sha)` creates no duplicate row).
   - Verifies concurrent upserts of the same repository and same commits across parallel threads succeed with zero duplicate-key exceptions and exact row counts.
   - Verifies `commits.author_email` persists internally and foreign-key constraint references `repositories(id)`.
   - Verifies force-push scenario: old cached commit rows remain in `commits` untouched when a new scan inserts different SHAs.
   - Verifies **only** `repositories` and `commits` tables exist (no `commit_analyses` / `commit_verifications`).

---

## 8. Confirmed Decisions (Resolved)

1. **Endpoint contract:** Single synchronous endpoint `POST /api/repositories/{owner}/{repo}/timeline/scan` with optional `{ authorLogin, authorName }` body; no separate `GET` endpoint in Group 3.
2. **Blank filter normalization:** Blank/missing `authorLogin` and `authorName` are both normalized to unset (`null`); reject only when both remain non-null after normalization.
3. **Unlinked author filter:** Identified via `authorName` (max `255` chars in request validation); no email or opaque-key matching.
4. **Lossless Git metadata:** `commits.author_name`, `commits.author_email`, and `commits.message` use `MEDIUMTEXT` (no silent truncation, mapped with `columnDefinition = "MEDIUMTEXT"` on `CommitEntity`); `commit.message` is stored verbatim; invalid/missing `commit.author.date` stores `NULL` without failing the scan.
5. **Transaction boundary:** All GitHub HTTP requests execute **outside** database transactions; repository and commit persistence run atomically in a single DB transaction only after upstream scanning succeeds (including `409` and missing/blank `default_branch`).
6. **Concurrency test strategy:** `ExecutorService` + `CountDownLatch` against Testcontainers MySQL 8.4 (zero extra dependencies).

---

## 9. Acceptance Criteria

- [ ] Flyway `V1__create_repositories_and_commits.sql` creates **only** `repositories` and `commits` (no `commit_analyses` or `commit_verifications`) and passes Hibernate `ddl-auto: validate` against MySQL 8.4.
- [ ] `repositories.github_repo_id` has a unique constraint; `commits.repository_id` references internal `repositories.id`; `(repository_id, sha)` is unique.
- [ ] `ScanProperties.timelineCommitLimit` enforces `@Min(1)` and `@Max(100)` (default `100`).
- [ ] Normal timeline scans (unfiltered or `authorLogin`) fetch at most 1 page of `timelineCommitLimit` commits on the actual `default_branch`, passing `?author={login}` when `authorLogin` is set.
- [ ] Unlinked `authorName` scans fetch up to `authorDiscoveryCommitLimit` (max 3 pages / 300 commits) and filter strictly unlinked commits in memory.
- [ ] Merge commits (`parent_count > 1`) are included in responses with `isSkipped: true`.
- [ ] Old cached commit rows remain in MySQL after force pushes, while API responses contain **only** commits from the current scan.
- [ ] Repository and commit upserts are atomic and concurrency-safe (zero duplicates, zero `500` duplicate-key races).
- [ ] `author_email` is persisted internally in `commits` and **never** exposed in any public API response DTO.
- [ ] Empty repositories (`409`) and `null`/blank `default_branch` upsert repository metadata and return an empty timeline (`200 OK`).
- [ ] No persistent ETag caching, PR metadata, diff fetching, AI calls, Redis, queues, or frontend changes are added.
- [ ] Unit and `@WebMvcTest` tests run Docker-free; persistence integration tests use Testcontainers MySQL 8.4.
- [ ] No new dependencies are added to `backend/build.gradle`.
