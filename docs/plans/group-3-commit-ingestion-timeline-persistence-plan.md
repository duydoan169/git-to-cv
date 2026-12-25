# Group 3 Implementation Plan: Commit Ingestion, Timeline & Persistence

- **Phase:** Phase 1 (v1.0) — Group 3
- **Specification:** `docs/specs/group-3-commit-ingestion-timeline-persistence.md` *(Approved)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Stack Baseline:** Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Jackson 3.1.8, Flyway 12.11.0, MySQL 8.4, Testcontainers 2.0.5, Gradle wrapper 9.9.4.

---

## 1. Execution Rules & Boundaries

- Run all Gradle commands from `backend/` (`.\gradlew.bat ...` on Windows PowerShell).
- **Do not add dependencies** to `backend/build.gradle`.
- **Create only `repositories` and `commits` tables** in `V1__create_repositories_and_commits.sql`. Do **not** create `commit_analyses` or `commit_verifications`.
- **No PR metadata, commit diffs, AI calls, persistent ETag caching, Redis, queues, or frontend work.**
- **Do not put** class-level `@Validated` on `CommitTimelineController`.
- **Do not modify** unrelated Group 1 or Group 2 files (only narrowly scoped updates to `ScanProperties`, `ConfigurationPropertiesValidationTest`, `GitHubClient`, `RestClientGitHubClient`, `RestClientGitHubClientTest`, `GitHubDiscoveryServiceImplTest` if constructor/record signature updates require it, and `OpenApiEndpointsTest` for the new service bean).
- **Planning artifacts vs. implementation scope:** Group 3 spec and plan are planning artifacts; do not modify or commit them during implementation unless separately authorized.
- **Test maintainability:** Keep tests concise, readable, and parameterized where it genuinely reduces boilerplate without sacrificing coverage. Do not split tests into extra classes solely to shorten files.
- **Do not read or commit** `.env`.

---

## 2. Task Dependency Overview

```text
Task 1 (ScanProperties @Max(100) + Request/Response DTOs)                 [independent]
Task 2 (GitHubClient & RestClientGitHubClient commit metadata + ?author=) [independent]
Task 3 (Flyway V1 + JPA Entities + Repositories + Testcontainers IT)      [independent]
         │
         ▼ (after Tasks 1, 2, 3)
Task 4 (CommitTimelineService + CommitTimelineServiceImpl + unit tests)
         │
         ▼
Task 5 (CommitTimelineController + @WebMvcTest + OpenApiEndpointsTest update)
         │
         ▼
Task 6 (Full Verification Run, Leakage Audit & Diff Review)
```

Tasks **1**, **2**, and **3** are independent and can be executed incrementally with review checkpoints (or in parallel).

---

## 3. Ordered Implementation Tasks

### Task 1: `ScanProperties` Cap & Group 3 Java `record` DTOs
- **Depends on:** None
- **Can run in parallel with:** Tasks 2, 3
- **Files to modify:**
  - `backend/src/main/java/org/example/backend/config/ScanProperties.java` *(add `@Max(100)` on `timelineCommitLimit` only)*
  - `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java` *(add `timelineCommitLimit` boundary tests: default `100`, accept `1`/`100`, reject `0`/`101`)*
- **Files to create:**
  - `backend/src/main/java/org/example/backend/model/dto/request/ScanTimelineRequest.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/CommitTimelineItemResponse.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/CommitTimelineResponse.java`
- **Actions:**
  1. Add `@Max(100)` alongside `@Min(1)` on `ScanProperties.timelineCommitLimit`.
  2. Create `ScanTimelineRequest(authorLogin, authorName)` allowing `null`/blank `authorLogin` (`@Pattern(regexp = "^$|^\\s+$|" + GitHubUrlParser.USERNAME_OR_OWNER_REGEX)`) and `authorName` (`@Size(max = 255)`).
  3. Create `CommitTimelineItemResponse` (**no** `email`/`authorEmail` field) and `CommitTimelineResponse` matching Spec §6.1.
- **Verify (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --no-daemon
  ```
- **Checkpoint:** Review DTO contracts and `ScanProperties` boundaries.

---

### Task 2: Minimal `GitHubClient` & `RestClientGitHubClient` Extension
- **Depends on:** None
- **Can run in parallel with:** Tasks 1, 3
- **Files to modify:**
  - `backend/src/main/java/org/example/backend/service/GitHubClient.java`
  - `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java`
  - `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java`
  - `backend/src/test/java/org/example/backend/service/impl/GitHubDiscoveryServiceImplTest.java` *(only updating `GitHubCommitDetail` / `GitHubCommitAuthor` record constructor call sites)*
- **Actions:**
  1. Extend `GitHubCommitDetail(GitHubCommitAuthor author, String message)` and `GitHubCommitAuthor(String name, String email, String date)`. Keeping `date` as `String` avoids failing an entire page scan during Jackson deserialization if an optional date is unparseable.
  2. Add 7-arg `listCommits(owner, repo, branch, author, page, perPage, ifNoneMatch)` on `GitHubClient`; keep existing 5-arg and 6-arg methods as `default` delegates passing `author = null`.
  3. In `RestClientGitHubClient.listCommits(...)`, append `.queryParam("author", author)` only when `author != null && !author.isBlank()`. Keep all retry, timeout, deadline, `409`, ETag, origin-check, and error-mapping rules unchanged.
  4. Add concise tests in `RestClientGitHubClientTest` verifying:
     - `?author={login}` is sent when non-blank and omitted when `null`/blank.
     - `commit.message` and `commit.author.date` deserialize cleanly as raw strings (including when omitted/`null`).
- **Verify (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*RestClientGitHubClientTest" --tests "*GitHubDiscoveryServiceImplTest" --no-daemon
  ```
- **Checkpoint:** Confirm all Group 2 tests still pass cleanly.

---

### Task 3: Flyway `V1`, JPA Entities, Repositories & Persistence Integration Test
- **Depends on:** None
- **Can run in parallel with:** Tasks 1, 2
- **Files to create:**
  - `backend/src/main/resources/db/migration/V1__create_repositories_and_commits.sql`
  - `backend/src/main/java/org/example/backend/model/entities/RepositoryEntity.java`
  - `backend/src/main/java/org/example/backend/model/entities/CommitEntity.java`
  - `backend/src/main/java/org/example/backend/repository/RepositoryJpaRepository.java`
  - `backend/src/main/java/org/example/backend/repository/CommitJpaRepository.java`
  - `backend/src/test/java/org/example/backend/repository/CommitPersistenceIntegrationTest.java`
- **Actions:**
  1. Write `V1__create_repositories_and_commits.sql` matching Spec §3 exactly:
     - `repositories`: `id` PK, unique `github_repo_id`, `owner`, `name`, `full_name`, `default_branch`, `html_url`, `description` (`TEXT`), `language`, `is_fork`, `is_archived`, `github_updated_at`, `last_scanned_at`, `created_at` (`DEFAULT CURRENT_TIMESTAMP(6)`), `updated_at` (`DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)`).
     - `commits`: `id` PK, FK `repository_id → repositories(id)`, `sha` (`VARCHAR(40)`), `author_login`, `author_name` (`MEDIUMTEXT`), `author_email` (`MEDIUMTEXT`), `committed_at`, `message` (`MEDIUMTEXT`), `parent_count`, `is_skipped`, `created_at` (`DEFAULT CURRENT_TIMESTAMP(6)`), unique `(repository_id, sha)`, index `(repository_id, committed_at DESC)`.
     - **No** `commit_analyses` or `commit_verifications` tables.
  2. Create `RepositoryEntity` and `CommitEntity` matching the SQL column definitions (using `columnDefinition = "MEDIUMTEXT"` for `author_name`, `author_email`, and `message`) and explicit UTC `Instant` timestamps so Hibernate `ddl-auto: validate` passes against MySQL 8.4.
  3. Create `RepositoryJpaRepository` and `CommitJpaRepository` with:
     - `findByGithubRepoId(long githubRepoId)`
     - Native atomic upsert for `repositories` (`INSERT INTO repositories (...) VALUES (...) ON DUPLICATE KEY UPDATE ...`) keeping internal `id` stable on rename/re-scan.
     - Native atomic upsert for `commits` (`INSERT INTO commits (...) VALUES (...) ON DUPLICATE KEY UPDATE sha = sha`) keyed by `(repository_id, sha)` so concurrent scans never fail with duplicate-key errors or overwrite immutable commit rows.
  4. Write `CommitPersistenceIntegrationTest` (`@SpringBootTest`, `@ActiveProfiles("test")`, `@Import(TestcontainersConfig.class)` — using `ExecutorService` + `CountDownLatch`, zero extra dependencies):
     - Verifies Flyway `V1` runs cleanly, Hibernate `ddl-auto: validate` passes, and **only** `repositories` and `commits` tables exist (ignoring `flyway_schema_history`).
     - Verifies `repositories` upsert creates once, updates mutable fields (including rename), and keeps internal `id` stable.
     - Verifies `commits` upsert is idempotent, stores `MEDIUMTEXT` values losslessly (including `author_email` internally and raw `message` verbatim), and enforces FK to `repositories(id)`.
     - Verifies concurrent parallel upserts of the same repository and same commits succeed with zero duplicate-key errors and exact row counts.
     - Verifies force-push preservation (inserting new SHAs keeps older cached rows untouched).
- **Verify (requires Docker):**
  ```powershell
  .\gradlew.bat test --tests "*CommitPersistenceIntegrationTest" --no-daemon
  ```
- **Checkpoint:** Review SQL schema, entity annotations, upsert queries, and MySQL 8.4 integration test results.

---

### Task 4: `CommitTimelineService` & Unit Tests
- **Depends on:** Tasks 1, 2, 3
- **Files to create:**
  - `backend/src/main/java/org/example/backend/service/CommitTimelineService.java`
  - `backend/src/main/java/org/example/backend/service/impl/CommitTimelineServiceImpl.java`
  - `backend/src/test/java/org/example/backend/service/impl/CommitTimelineServiceImplTest.java`
- **Actions:**
  1. Define `CommitTimelineService.scanTimeline(String owner, String repo, ScanTimelineRequest request)`.
  2. Implement `CommitTimelineServiceImpl` with clean separation between network I/O and persistence:
     - **Normalize & validate filter:** Blank/missing `authorLogin` and `authorName` → `null`; reject if **both** remain non-null (`400 VALIDATION_ERROR`).
     - **GitHub requests outside transactions:** Do **not** annotate `scanTimeline(...)` with `@Transactional`. Call `gitHubClient.getRepository(owner, repo)`, validate required fields (`id > 0`, non-blank `name`, non-null `owner.login`, non-null `isPrivate`), reject `private: true` (`404`) and malformed (`502`).
     - **Empty / null-or-blank `default_branch`:** Skip `listCommits` when `default_branch` is null/blank; catch `409 GITHUB_EMPTY_REPOSITORY` from `listCommits`. In both cases, persist/update the repository row in the DB transaction and return an empty timeline (`200 OK`).
     - **Normal scan (unfiltered or `authorLogin`):** Single page with `per_page = ScanProperties.timelineCommitLimit()` (max 100), passing `author = authorLogin` when present; `truncated = (response.nextPageUrl() != null)`.
     - **Unlinked `authorName` scan:** Loop using `remaining = limit - scannedCommits` and `pageSize = Math.min(100, remaining)` up to `ScanProperties.authorDiscoveryCommitLimit()` (max 3 pages / 300). Stop on empty page, `pageCommits.size() > remaining` (`truncated = true`), `scannedCommits == limit` (`truncated = response.nextPageUrl() != null`), or `nextPageUrl == null`. Filter strictly to commits with no linked `author.login` and non-null normalized `commit.author.name` matching normalized `authorName` case-insensitively.
     - **Commit normalization & safety:**
       - Require valid `sha` (non-blank, `<= 40`) and non-null `parents`; otherwise log warning and skip without fabricating `parentCount`.
       - Tolerate null nested `commit`/`commit.author` (optional fields become `NULL`).
       - Parse `commit.author.date` safely to UTC `Instant` (`NULL` if missing/blank/unparseable).
       - Preserve raw `commit.message` verbatim (`NULL` if absent).
       - Normalize `author_name` (trim + collapse whitespace, blank → `NULL`) and `author_email` (trim + lowercase, blank → `NULL`, lossless, never logged or returned).
       - Set `parentCount = parents.size()`, `isSkipped = (parentCount > 1)`. Include merge commits in response.
     - **Single transactional persistence boundary:** Persist repository upsert (setting `last_scanned_at` and `updated_at`) and all matching valid commits atomically **only after** upstream scanning succeeds (via `TransactionTemplate` so no self-invocation proxy pitfall occurs). Never touch the DB on upstream failure.
     - **Response scope:** Build `CommitTimelineResponse` strictly from the current scan results in GitHub's branch order (`scannedCommits` = all inspected upstream commits; `skippedMergeCommits` = merge commits in returned `commits`).
  3. Write concise `CommitTimelineServiceImplTest` (Docker-free, mocked `GitHubClient`, repositories, and `TransactionTemplate` / synchronous callback) covering all cases in Spec §7.3.
- **Verify (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*CommitTimelineServiceImplTest" --no-daemon
  ```
- **Checkpoint:** Review transaction boundary, pagination edge cases, metadata handling, and response semantics.

---

### Task 5: `CommitTimelineController` & `@WebMvcTest` Slice Tests
- **Depends on:** Tasks 1, 4
- **Files to create:**
  - `backend/src/main/java/org/example/backend/controller/CommitTimelineController.java`
  - `backend/src/test/java/org/example/backend/controller/CommitTimelineControllerTest.java`
- **Files to modify:**
  - `backend/src/test/java/org/example/backend/config/OpenApiEndpointsTest.java` *(add `@MockitoBean CommitTimelineService` — same pattern approved in Group 2 Task 6 because the test uses bare `@WebMvcTest`)*
- **Actions:**
  1. Create `CommitTimelineController` mapped to `/api/repositories` (**no** class-level `@Validated`):
     - `POST /{owner}/{repo}/timeline/scan` with optional `@Valid @RequestBody(required = false) ScanTimelineRequest request`.
     - Reuse `GitHubUrlParser` constants for `@Size` / `@Pattern` on `owner` and `repo`, plus concise OpenAPI `@Tag`/`@Operation` annotations.
  2. Write concise, parameterized `CommitTimelineControllerTest` (`@WebMvcTest(CommitTimelineController.class)`, `@EnableConfigurationProperties(CorsProperties.class)`, `@MockitoBean CommitTimelineService`) covering:
     - Valid requests (empty body, `authorLogin`, blank `authorLogin`, `authorName`, blank `authorName`) → `200 OK`.
     - Invalid `owner`/`repo`/`authorLogin`/`authorName` and conflicting filters → `400 VALIDATION_ERROR`.
     - Absence of `"email"` and `"authorEmail"` in serialized JSON.
     - `GitHubApiException` mappings (`404`, `429`, `502`, `504`) to Group 1 `ErrorResponse`.
- **Verify (Docker-free):**
  ```powershell
  .\gradlew.bat test --tests "*CommitTimelineControllerTest" --tests "*OpenApiEndpointsTest" --no-daemon
  ```
- **Checkpoint:** Review controller contracts, validation behavior, and OpenAPI compatibility.

---

### Task 6: Full Verification Run, Leakage Audit & Diff Review
- **Depends on:** Tasks 1–5
- **Files modified:** None
- **Verification commands:**
  1. Run full Docker-free regression suite (Tasks 1–5 + Groups 1–2):
     ```powershell
     .\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --tests "*CorsConfigTest" --tests "*OpenApiConfigTest" --tests "*OpenApiEndpointsTest" --tests "*ErrorResponseSerializationTest" --tests "*GlobalExceptionHandlerTest" --tests "*GitHubUrlParserTest" --tests "*GitHubLinkHeaderParserTest" --tests "*RestClientGitHubClientTest" --tests "*GitHubDiscoveryServiceImplTest" --tests "*GitHubControllerTest" --tests "*CommitTimelineServiceImplTest" --tests "*CommitTimelineControllerTest" --no-daemon
     ```
  2. Run full backend suite including Testcontainers MySQL 8.4 (`CommitPersistenceIntegrationTest` + `BackendApplicationTests`):
     ```powershell
     .\gradlew.bat test --no-daemon
     ```
  3. **Diff hygiene & leakage audit:**
     - Confirm zero `ghp_`, `github_pat_`, or `Authorization`/token/email logging in `backend/src`.
     - Confirm zero `email` / `authorEmail` fields in any response DTO under `model/dto/response`.
     - Confirm `git status --short` contains only expected Group 3 backend files (and planning artifacts separately, not modified during implementation unless authorized).
     - Confirm `backend/build.gradle`, `application.yaml`, `frontend/`, and Group 1–2 docs remain untouched.

---

## 4. Complete Expected File Change List (During Implementation)

*(Lists backend implementation files only. Group 3 spec and plan are planning artifacts maintained during planning/review.)*

### Created — Production
- `backend/src/main/resources/db/migration/V1__create_repositories_and_commits.sql`
- `backend/src/main/java/org/example/backend/model/entities/RepositoryEntity.java`
- `backend/src/main/java/org/example/backend/model/entities/CommitEntity.java`
- `backend/src/main/java/org/example/backend/repository/RepositoryJpaRepository.java`
- `backend/src/main/java/org/example/backend/repository/CommitJpaRepository.java`
- `backend/src/main/java/org/example/backend/model/dto/request/ScanTimelineRequest.java`
- `backend/src/main/java/org/example/backend/model/dto/response/CommitTimelineItemResponse.java`
- `backend/src/main/java/org/example/backend/model/dto/response/CommitTimelineResponse.java`
- `backend/src/main/java/org/example/backend/service/CommitTimelineService.java`
- `backend/src/main/java/org/example/backend/service/impl/CommitTimelineServiceImpl.java`
- `backend/src/main/java/org/example/backend/controller/CommitTimelineController.java`

### Created — Tests
- `backend/src/test/java/org/example/backend/repository/CommitPersistenceIntegrationTest.java`
- `backend/src/test/java/org/example/backend/service/impl/CommitTimelineServiceImplTest.java`
- `backend/src/test/java/org/example/backend/controller/CommitTimelineControllerTest.java`

### Modified
- `backend/src/main/java/org/example/backend/config/ScanProperties.java` *(`@Max(100)` on `timelineCommitLimit` only)*
- `backend/src/main/java/org/example/backend/service/GitHubClient.java` *(commit `message`/`date` + `author`-filtered `listCommits` overload)*
- `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java` *(optional `?author=` query param)*
- `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java` *(`timelineCommitLimit` boundary tests)*
- `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java` *(`?author=` + `message`/`date` tests)*
- `backend/src/test/java/org/example/backend/service/impl/GitHubDiscoveryServiceImplTest.java` *(record constructor updates only)*
- `backend/src/test/java/org/example/backend/config/OpenApiEndpointsTest.java` *(`@MockitoBean CommitTimelineService`)*

*(No changes to `backend/build.gradle`, `application.yaml`, `frontend/`, or Group 1–2 docs.)*
