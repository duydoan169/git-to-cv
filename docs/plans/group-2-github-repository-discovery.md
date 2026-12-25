# Group 2 Implementation Plan: GitHub Repository Discovery and Author Selection

- **Phase:** Phase 1 (v1.0) — Group 2
- **Specification:** `docs/specs/group-2-github-repository-discovery.md` *(Draft — awaiting human approval)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Stack Baseline:** Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Gradle wrapper 9.9.4, `spring-boot-starter-restclient`, Jackson 3 (`3.1.8`).

---

## 1. Execution Rules & Boundaries

- Run all Gradle commands from `backend/` (`.\gradlew.bat ...` on Windows PowerShell).
- **Do not add dependencies** to `backend/build.gradle` (no `spring-retry`, no WireMock/MockWebServer).
- **Do not create** database tables, JPA entities, Spring Data repositories, or Flyway migrations (`backend/src/main/resources/db/migration/` stays `.gitkeep` only).
- **Do not implement** Group 3's 100-commit timeline scan or repository/commit persistence.
- **Do not put** class-level `@Validated` on `GitHubController` so validation errors route through `HandlerMethodValidationException`.
- **Do not modify** `frontend/`, `project_context.md`, Group 1 docs, or Group 1 config/exception classes (`GitHubProperties`, `HttpProperties`, `CorsConfig`, `ErrorResponse`, `ApiException`, `GlobalExceptionHandler`) — with the **sole exception** of adding `@Max(300)` to `ScanProperties.authorDiscoveryCommitLimit` (if not already present) and adding its corresponding validation test in `ConfigurationPropertiesValidationTest`.
- **Planning artifacts vs. implementation scope:** `docs/specs/group-2-github-repository-discovery.md` and `docs/plans/group-2-github-repository-discovery.md` are planning artifacts that may be revised during planning/review before implementation approval. Once implementation begins, implementation changes are limited strictly to the backend files listed in Section 5; do not modify or commit planning documents during implementation unless separately authorized.
- **Do not read or commit** `.env`.
- Follow the existing layered packages under `org.example.backend` (`config`, `controller`, `exception`, `model/{dto/{request,response},enums}`, `service`, `service/impl`, `util`).

---

## 2. Task Dependency Overview

```text
Task 1 (Compatibility Verification: RestClient + MockRestServiceServer + Jackson 3)
   ├──▶ Task 2 (GitHubUrlParser & GitHubLinkHeaderParser + tests)       [independent]
   ├──▶ Task 3 (GitHubApiException + DTO records + AuthorType enum)      [independent]
   └──▶ Task 4 (GitHubClientConfig + GitHubClient + RestClientGitHubClient + tests)
            │           [depends on Task 1, Task 2 (Link parser), Task 3 (GitHubApiException)]
            ▼
        Task 5 (GitHubDiscoveryService + GitHubDiscoveryServiceImpl + tests)
                        [depends on Task 2 (UrlParser), Task 3 (DTOs), Task 4 (GitHubClient)]
            ▼
        Task 6 (GitHubController + @WebMvcTest slice tests)
                        [depends on Task 3 (DTOs), Task 5 (Service)]
            ▼
        Task 7 (Full Verification Run & Diff Review)
```

Tasks **2** and **3** can run in parallel right after Task 1.

---

## 3. Ordered Implementation Tasks

### Task 1: Baseline Compatibility Check (Read-Only)
- **Depends on:** None
- **Files modified:** None
- **Actions:**
  1. Confirm `MockRestServiceServer` and `RestClient` test binding availability in `backend/build.gradle`'s existing dependencies (`org.springframework.test.web.client.MockRestServiceServer`).
  2. Verify in Spring Framework `7.1.0` that binding `MockRestServiceServer.bindTo(builder)` and then calling `builder.clone().build()` per attempt preserves mock interception without replacing the mock request factory (supporting the injectable `Function<Duration, RestClient> restClientProvider` abstraction used in Task 4). *(Do not assume compatibility until verified.)*
  3. Verify per-attempt read-timeout behavior when reusing a single `java.net.http.HttpClient` instance with `JdkClientHttpRequestFactory.setReadTimeout(...)` in Spring Framework `7.1.0` (confirming timeouts apply per request without leaking or mutating previous attempts). *(Do not assume compatibility until verified.)*
  4. Verify `@JsonProperty` annotations (`com.fasterxml.jackson.annotation.JsonProperty`) work cleanly with Jackson 3 (`tools.jackson.databind.ObjectMapper` `3.1.8`) inside `RestClient`. *(Do not assume compatibility until verified.)*
- **Expected result:** Confirmed imports, verified per-attempt timeout and mock-interception behavior via `restClientProvider`, and verified Jackson 3 mapping with zero new dependencies added to `backend/build.gradle`.
- **Note:** If `MockRestServiceServer` cannot be resolved from existing dependencies, or if any verification above fails, stop and confirm before changing design or `backend/build.gradle`.

---

### Task 2: URL & `Link` Header Utilities
- **Depends on:** Task 1
- **Can run in parallel with:** Task 3
- **Files to create:**
  - `backend/src/main/java/org/example/backend/util/GitHubUrlParser.java`
  - `backend/src/main/java/org/example/backend/util/GitHubLinkHeaderParser.java`
  - `backend/src/test/java/org/example/backend/util/GitHubUrlParserTest.java`
  - `backend/src/test/java/org/example/backend/util/GitHubLinkHeaderParserTest.java`
- **Actions:**
  1. Implement `GitHubUrlParser` returning a `record ParsedRepository(String owner, String repo)` and exposing shared validation constants reused by `GitHubController`:
     - `USERNAME_OR_OWNER_MAX_LENGTH = 39`, `USERNAME_OR_OWNER_REGEX = "^(?!.*--)[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$"` (rejects leading, trailing, and consecutive hyphens `--`).
     - `REPO_MAX_LENGTH = 100`, `REPO_REGEX = "^(?!(?:\\.|\\.\\.)$)[A-Za-z0-9._-]{1,100}$"` (allows `.`, `_`, and `--`; rejects `.` and `..`).
     - Accept **only** `https://github.com/{owner}/{repo}` with optional trailing `/` and optional `.git` suffix (reject `http://`).
     - Strip optional trailing `.git` **before** validating the `repo` segment; reject if empty, `.`, or `..`.
     - Reject non-`github.com` hosts, non-HTTPS schemes, deep links, query params, fragments, bare `owner/repo` shorthand, blank inputs, and path-traversal segments.
     - Throw `IllegalArgumentException` with a concise safe message on invalid input (keeping Task 2 completely independent of Task 3's `GitHubApiException`; `GitHubDiscoveryServiceImpl` translates this into `GitHubApiException.invalidRepositoryUrl(...)`).
  2. Implement `GitHubLinkHeaderParser.extractNextUrl(String linkHeader)` parsing RFC 8288 comma-separated entries and returning the URL matching `rel="next"`, or `null`.
- **Tests (Docker-free):**
  - `GitHubUrlParserTest`: valid URL variants (including `.`, `_`, `--` in repo name), `.git` normalization, trailing slash, and `IllegalArgumentException` on rejected `http://`, hosts, deep links, queries, fragments, shorthand, traversal, `https://github.com/owner/.git` (and `https://github.com/owner/.git/` — empty repo name after stripping `.git`), invalid owner (leading/trailing/consecutive hyphens, length `> 39`), and invalid repo (length `> 100`).
  - `GitHubLinkHeaderParserTest`: single/multiple links, missing/blank header, no `rel="next"`, quoted/whitespace variations.
- **Verify:** `.\gradlew.bat test --tests "*GitHubUrlParserTest" --tests "*GitHubLinkHeaderParserTest" --no-daemon`

---

### Task 3: Exception Subclass, Enum, Java `record` DTOs, and `ScanProperties` Cap
- **Depends on:** Task 1
- **Can run in parallel with:** Task 2
- **Files to create:**
  - `backend/src/main/java/org/example/backend/exception/GitHubApiException.java`
  - `backend/src/main/java/org/example/backend/model/enums/AuthorType.java`
  - `backend/src/main/java/org/example/backend/model/dto/request/ResolveRepositoryRequest.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/RepositorySummaryResponse.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/RepositoryDetailsResponse.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/PagedRepositoriesResponse.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/AuthorCandidateResponse.java`
  - `backend/src/main/java/org/example/backend/model/dto/response/AuthorDiscoveryResponse.java`
- **Files to modify:**
  - `backend/src/main/java/org/example/backend/config/ScanProperties.java` *(narrowly scoped: add `@Max(300)` to `authorDiscoveryCommitLimit` only)*
  - `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java` *(add `authorDiscoveryCommitLimit` min/max/default assertions)*
- **Actions:**
  1. Create `GitHubApiException extends ApiException` with static factory methods matching Spec Section 6 (`invalidRepositoryUrl`, `resourceNotFound`, `authError`, `accessForbidden`, `rateLimited`, `upstreamError`, `timeout`). Ensure messages never contain tokens or raw upstream payloads.
  2. Create `AuthorType` enum: `GITHUB_ACCOUNT`, `UNLINKED_GIT_AUTHOR`.
  3. Create all request/response DTOs as Java `record`s matching Spec Section 4 (no `email` field on `AuthorCandidateResponse`).
  4. In `ScanProperties`, add `@Max(300)` to `authorDiscoveryCommitLimit` (keeping `@Min(1)` and default `300` in `application.yaml` unchanged). Do **not** modify any other Group 1 configuration class.
- **Tests (Docker-free):**
  - `ConfigurationPropertiesValidationTest`: verify `ScanProperties.authorDiscoveryCommitLimit` defaults to `300`, accepts `1` and `300`, and rejects `0` and `301`.
- **Verify:** `.\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --no-daemon`

---

### Task 4: Shared `GitHubClient` & `RestClient` Configuration
- **Depends on:** Task 1, Task 2 (`GitHubLinkHeaderParser`), Task 3 (`GitHubApiException`)
- **Files to create:**
  - `backend/src/main/java/org/example/backend/config/GitHubClientConfig.java`
  - `backend/src/main/java/org/example/backend/service/GitHubClient.java`
  - `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java`
  - `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java`
- **Actions:**
  1. In `GitHubClientConfig`, configure a shared Java 21 `java.net.http.HttpClient` bean (`connectTimeout` set to `Math.min(gitHubProperties.connectTimeoutMs(), httpProperties.analyzeTimeBudgetMs())`) and a base `RestClient.Builder` (named bean, e.g., `@Bean("githubRestClientBuilder")`) with:
     - `baseUrl(gitHubProperties.baseUrl())`
     - Default headers: `Authorization: Bearer <token>`, `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`, `User-Agent: git-to-cv`
  2. Define `GitHubClient` interface with `listUserRepositories` (passing `type=owner&sort=updated&direction=desc&per_page=...&page=...`), `getRepository`, `listCommits` (with `ifNoneMatch` parameter and `default` convenience overloads), plus nested upstream records (`GitHubResponse<T>`, `GitHubRepository` with boxed `Long id`, `@JsonProperty("private") Boolean isPrivate`, and explicit `@JsonProperty` annotations for `full_name`, `default_branch`, `html_url`, `updated_at`; `GitHubUser`, `GitHubCommit`, `GitHubCommitDetail`, `GitHubCommitAuthor`, `GitHubCommitParent`).
  3. Implement `RestClientGitHubClient`:
     - Uses `HttpProperties.maxRetries()` for bounded retry loop (`1 + maxRetries` attempts max) **and** `HttpProperties.analyzeTimeBudgetMs()` for an overall request deadline (`clock.instant().plusMillis(...)`).
     - **Per-attempt timeout capping & `RestClient` construction:** Injects `Function<Duration, RestClient> restClientProvider`. Before each HTTP attempt, computes `remainingBudgetMs = Duration.between(clock.instant(), deadline).toMillis()`, fails fast with `504` (`GITHUB_TIMEOUT`) if `remainingBudgetMs <= 0`, computes `effectiveTimeout = Duration.ofMillis(Math.min(gitHubProperties.readTimeoutMs(), remainingBudgetMs))`, and invokes `restClientProvider.apply(effectiveTimeout)` to obtain the attempt-scoped `RestClient`.
       - **Production implementation** (configured in `GitHubClientConfig`): clones the configured base `RestClient.Builder`, creates a new `JdkClientHttpRequestFactory` wrapping the **same shared Java `HttpClient`** instance (preserving connection pooling), sets `setReadTimeout(effectiveTimeout)`, installs the factory on the cloned builder, and builds/returns the attempt-scoped `RestClient`. Never assume mutating or creating a request factory updates an already-built `RestClient`. *(Note: `HttpClient.connectTimeout` stays fixed at client build time; the per-request `HttpRequest.timeout(...)` bounds the attempt's exchange duration.)*
       - **Test implementation** (in `RestClientGitHubClientTest`): binds `MockRestServiceServer` to a `RestClient.Builder`, records the requested `Duration` on each call, clones the mock-bound builder, and returns `builder.clone().build()` **without** replacing its mock request factory so `MockRestServiceServer` intercepts every attempt while exercising the real retry and response-handling logic.
     - Retries **only** `429`, `502`, `503`, `504`, and rate-limit `403` (`X-RateLimit-Remaining: 0` or `Retry-After` present).
     - Fails immediately (no retry) on `400`, `401`, non-rate-limit `403`, `404`, `409` (surface `409` cleanly for empty repo handling in author discovery), `422`, and other unexpected `5xx` responses (e.g., `500`).
     - **Retry-wait cap & overall deadline error mapping:**
       - Parses `Retry-After` (delta-seconds or HTTP-date relative to `Clock`) and `X-RateLimit-Reset` (falling back to bounded exponential backoff `250ms * 2^(attempt - 1)`).
       - If a server-requested retry wait exceeds the **5-second (`5_000ms`) cap**, fails immediately with **`429` (`GITHUB_RATE_LIMITED`)**.
       - If the **overall request deadline** is exhausted (`waitMs > remainingBudgetMs` or `remainingBudgetMs <= 0`, before sleeping or after an attempt), always fails immediately with **`504` (`GITHUB_TIMEOUT`)**, regardless of whether the preceding retryable response was `429`, `502`, `503`, `504`, or rate-limit `403`.
       - If **retries are exhausted while time remains**, maps the error according to the final upstream response (`429`/rate-limit `403` → `429 GITHUB_RATE_LIMITED`; `502`/`503`/`504` → `502 GITHUB_UPSTREAM_ERROR`).
     - **Exception-handling order (most specific first):**
       1. **HTTP status exceptions first** (via `RestClient` status handling / `RestClientResponseException`): handle `409 Conflict` on commit-listing (`GET /repos/{owner}/{repo}/commits`) **before** generic `4xx`/client-error mapping so empty-repository handling is preserved; route `429`/`502`/`503`/`504`/rate-limit `403` through the retry policy; map `400`/`401`/non-rate-limit `403`/`404`/`422`/other `5xx` (and `409` on non-commit endpoints) to their specified `GitHubApiException` statuses.
       2. **`ResourceAccessException`:** handle timeout/transport failures as `504` (`GITHUB_TIMEOUT`).
       3. **JSON deserialization, message conversion, and unsupported content-type failures** (`HttpMessageConversionException`, `UnknownContentTypeException`, or a `RestClientException` specifically wrapping a Jackson/JSON parsing or mapping cause) — plus `null` response body on `200 OK`: translate to `502` (`GITHUB_UPSTREAM_ERROR`) with safe message `"GitHub API returned an invalid response"` (never exposing raw bodies or parser details).
       - Never place a broad `RestClientException` catch ahead of HTTP status or `ResourceAccessException` handling, so status codes and transport timeouts are never accidentally converted into `502`.
     - **Off-host authorization leakage prevention:** Construct pagination requests strictly from validated `(username/owner, repo, branch, page, perPage)` values against `GitHubProperties.baseUrl()` rather than blindly following arbitrary `Link` header URLs. If a supplied URL is ever followed directly, validate that its origin (scheme, host, and effective port) matches `GitHubProperties.baseUrl()` before sending the request; reject off-host URLs with `502` (`GITHUB_UPSTREAM_ERROR`) without attaching `Authorization` or issuing the request.
     - Sends `If-None-Match` when provided and maps `304 Not Modified` to `GitHubResponse(null, etag, true, null)`.
     - Captures `ETag` and `Link` `rel="next"` URL (via `GitHubLinkHeaderParser`) on `200 OK`.
     - Maps `ResourceAccessException` (connect/read timeout) to `GitHubApiException.timeout(...)` (`504`).
     - Injects `Clock`, `LongConsumer` sleeper, and `Function<Duration, RestClient> restClientProvider` so HTTP behavior tests keep `MockRestServiceServer` interception intact while recording the exact timeout requested for each attempt.
- **Tests (Docker-free):** `RestClientGitHubClientTest` using `MockRestServiceServer` (with mock-bound `restClientProvider` returning `mockBoundBuilder.clone().build()` — never replacing the mock request factory):
  - Headers verification (`Authorization`, `Accept`, `X-GitHub-Api-Version`, `User-Agent`).
  - Query params for `listUserRepositories` (`type=owner`, `sort=updated`, `direction=desc`, `per_page`, `page`), `listCommits`, and path variables for `getRepository`.
  - `@JsonProperty("private")` deserialization: `"private": true` → `Boolean.TRUE`, `"private": false` → `Boolean.FALSE`, missing/`null` → `null`.
  - `Link` `rel="next"` extraction and `ETag` / `If-None-Match` / `304 Not Modified`.
  - Retry behavior on `429`, `502`, `503`, `504`, and rate-limit `403` honoring `HttpProperties.maxRetries()`, `Retry-After`, and `X-RateLimit-Reset`.
  - Wait > `5s` fails immediately with `429` (`GITHUB_RATE_LIMITED`).
  - Overall request deadline exhaustion (`analyzeTimeBudgetMs`) always returns `504` (`GITHUB_TIMEOUT`), regardless of preceding retryable status (`429`, `502`, `503`, `504`, rate-limit `403`).
  - Retries exhausted **with time remaining** map according to the final upstream response (`429`/rate-limit `403` → `429 GITHUB_RATE_LIMITED`; `502`/`503`/`504` → `502 GITHUB_UPSTREAM_ERROR`).
  - Per-attempt timeout passed to `restClientProvider` is recorded and verified to be capped to `Math.min(readTimeoutMs, remainingBudgetMs)` (and production `JdkClientHttpRequestFactory` construction in `GitHubClientConfig` is unit-tested independently to verify the requested read timeout is applied).
  - No retry on `400`, `401`, non-rate-limit `403`, `404`, `409`, `422`, and `500`.
  - `null` body on `200 OK`, malformed/truncated JSON, and deserialization type mismatches (e.g., `"id": "abc"`) map to `502` (`GITHUB_UPSTREAM_ERROR`) with safe message and no raw JSON/parser details leaked.
  - Regression test: `409 Conflict` on commit-listing is handled **before** generic `4xx` client-error mapping so empty-repository handling is preserved.
  - Off-host authorization leakage prevention: verifies pagination uses validated parameters against `GitHubProperties.baseUrl()`, and any off-host `Link`/supplied URL (different scheme, host, or port) is rejected with `502` (`GITHUB_UPSTREAM_ERROR`) without sending `Authorization` or issuing a request.
  - Timeout mapping to `504` (`GITHUB_TIMEOUT`).
  - Token redaction check (exception messages never contain the dummy token).
- **Verify:** `.\gradlew.bat test --tests "*RestClientGitHubClientTest" --no-daemon`

---

### Task 5: Discovery & Author-Selection Service
- **Depends on:** Task 2 (`GitHubUrlParser`), Task 3 (DTOs & `AuthorType`), Task 4 (`GitHubClient`)
- **Files to create:**
  - `backend/src/main/java/org/example/backend/service/GitHubDiscoveryService.java`
  - `backend/src/main/java/org/example/backend/service/impl/GitHubDiscoveryServiceImpl.java`
  - `backend/src/test/java/org/example/backend/service/impl/GitHubDiscoveryServiceImplTest.java`
- **Actions:**
  1. `listOwnedRepositories(String username, int page, int perPage)`:
     - Calls `gitHubClient.listUserRepositories(username, page, perPage)`.
     - Validates required upstream fields (`id > 0`, non-blank `name`, non-null `owner` with non-blank `login`, non-null `isPrivate`); throws `502` (`GITHUB_UPSTREAM_ERROR`) if malformed (never assumes unknown visibility means public). Preserves `defaultBranch` as `null` if upstream omits/blanks it.
     - Defensively filters out repositories where `Boolean.TRUE.equals(repo.isPrivate())` before returning results.
     - Maps remaining public repos (forks and archived included) into `RepositorySummaryResponse`.
     - Sets `hasNext = response.nextPageUrl() != null`.
  2. `resolveRepository(String url)`:
     - Parses URL with `GitHubUrlParser`, translating `IllegalArgumentException` into `GitHubApiException.invalidRepositoryUrl(...)` (`400 Bad Request`, `INVALID_REPOSITORY_URL`).
     - Calls `gitHubClient.getRepository(owner, repo)`.
     - Validates required upstream fields (`id > 0`, non-blank `name`, non-null `owner` with non-blank `login`, non-null `isPrivate`); throws `502` (`GITHUB_UPSTREAM_ERROR`) if malformed.
     - Rejects `Boolean.TRUE.equals(repo.isPrivate())` with `GitHubApiException.resourceNotFound(...)` (`404`).
     - Returns `RepositoryDetailsResponse` with stable numeric `githubRepoId` and actual `defaultBranch` (`null` if upstream omits/blanks it — never fabricated).
     - Does **not** call `listCommits`.
  3. `discoverAuthors(String owner, String repo)`:
     - Always resolves repo server-side via `gitHubClient.getRepository(owner, repo)` to get actual `defaultBranch` (validates required fields including non-null `isPrivate`, rejects `private: true`).
     - If `defaultBranch` is `null` or blank, returns empty `AuthorDiscoveryResponse` (`defaultBranch: null`, `scannedCommits: 0`, `excludedMergeCommits: 0`, `truncated: false`, `authors: []`) **without** calling `listCommits`.
     - Loops `page = 1` up to `maxPages = ceil(authorDiscoveryCommitLimit / 100.0)` (default `3` pages, `100` per page).
     - Handles empty repository (`409`) by returning empty `AuthorDiscoveryResponse`.
     - Processes at most `remaining = limit - scannedCommits` commits per page; stops when `nextPageUrl == null`, page is empty, or limit is reached.
     - Sets `truncated = (pageCommits.size() > remaining) || (limitReached && response.nextPageUrl() != null)`.
     - Excludes merge commits (`parents.size() > 1`), counting them in `excludedMergeCommits`. Excludes `null` commit elements or commits with `null` `parents` (logs warning, does **not** fabricate `0` parents).
     - Separates `GITHUB_ACCOUNT` (`author.login`, `displayName = login`) from `UNLINKED_GIT_AUTHOR` (`commit.author.name`/`email`) using **namespaced deduplication keys**:
       - Linked GitHub account: `github:{lowercaseLogin}` (`displayName = login`).
       - Unlinked authors across all four name/email combinations (including `commit.commit()` / `commit.commit().author()` null):
         1. Neither name nor email → single shared key `unknown:`, `displayName = "Unknown author"`.
         2. Email only → key `email:{normalizedEmail}`, `displayName = "Unknown author"`.
         3. Name only → key `name:{normalizedName}` (lowercased normalized `name`), `displayName =` normalized `name`.
         4. Both name and email → key `email:{normalizedEmail}`, `displayName =` normalized `name`.
       - Maps to `AuthorCandidateResponse` with **no email exposed**.
       - When multiple commits share the same normalized email (`email:{normalizedEmail}`) with different names, preserves commit traversal order and uses the **first-seen non-blank normalized name** as `displayName` (promoting a later non-blank name if earlier commits for that email had blank names).
     - Sorts candidates deterministically (`GITHUB_ACCOUNT` first, then descending `commitCount`, then case-insensitive `displayName`).
- **Tests (Docker-free):** `GitHubDiscoveryServiceImplTest` (mocked `GitHubClient`):
  - Owned repos include public forks/archived, defensively filter out `private: true` repos, preserve `hasNext` true/false, and reject malformed repo payloads (including `private: null`) with `502`.
  - Resolve translates `GitHubUrlParser`'s `IllegalArgumentException` into `GitHubApiException.invalidRepositoryUrl(...)` (`400`, `INVALID_REPOSITORY_URL`).
  - Resolve returns numeric ID and non-`main` `defaultBranch`, preserves `null` `defaultBranch`, rejects malformed payload (`502`, including `private: null`) and `private: true` repo (`404`), never calls `listCommits`.
  - Author discovery with `null` or blank `default_branch` returns empty `AuthorDiscoveryResponse` and verifies **zero** calls to `listCommits`.
  - Author discovery enforces 300-commit / 3-page cap and sets `truncated = true` when more pages exist.
  - Author discovery with non-multiple-of-100 limit (e.g., `250`) where the final page contains more commits than remaining limit stops at `250` and sets `truncated = true`.
  - Author discovery stops early when `nextPageUrl == null` or page is empty.
  - Merge commits (`parents.size() > 1`) and commits with missing/`null` `parents` are excluded without fabricating `0` parents; normal (`1`) and initial (`0`) commits are included.
  - Linked `login` (`displayName = login`) and unlinked `commit.author.name` remain separate even when strings match.
  - Unlinked author tests covering all four combinations with namespaced keys:
    - Neither name nor email (multiple commits collapse into one `unknown:` / `"Unknown author"` candidate).
    - Email but no name (deduplicated by `email:{normalizedEmail}`; `displayName = "Unknown author"`, no email leaked).
    - Name but no email (deduplicated by `name:{normalizedName}`; `displayName =` normalized name).
    - Both name and email (deduplicated by `email:{normalizedEmail}`; `displayName =` normalized name, no email leaked).
  - Deduplication key collision prevention: an email-only author whose normalized email is `alex` (`email:alex`) does **not** collide with a name-only author whose normalized name is `alex` (`name:alex`) or a linked GitHub account with login `alex` (`github:alex`).
  - Multiple commits sharing the same normalized email with different names preserve commit traversal order and use the **first-seen non-blank normalized name** as `displayName` (including blank name followed by non-blank name).
  - Missing `commit.commit()` / `commit.commit().author()` handled safely.
  - Empty repo (`409`) returns empty author list.
- **Verify:** `.\gradlew.bat test --tests "*GitHubDiscoveryServiceImplTest" --no-daemon`

---

### Task 6: REST Controller & `@WebMvcTest` Slice Tests
- **Depends on:** Task 3 (DTOs), Task 5 (`GitHubDiscoveryService`)
- **Files to create:**
  - `backend/src/main/java/org/example/backend/controller/GitHubController.java`
  - `backend/src/test/java/org/example/backend/controller/GitHubControllerTest.java`
- **Actions:**
  1. Create `GitHubController` mapped to `/api/github` (**no** class-level `@Validated`):
     - `GET /users/{username}/repositories` (`page` default `1`, `perPage` default `30`)
     - `POST /repositories/resolve` (`@Valid @RequestBody ResolveRepositoryRequest`)
     - `GET /repositories/{owner}/{repo}/authors` *(no `branch` query parameter)*
  2. Reuse `GitHubUrlParser` shared constants for `@Size` / `@Pattern` on `username`, `owner` (max `39`, no leading/trailing/consecutive hyphens), and `repo` (max `100`, `[A-Za-z0-9._-]`, rejecting `.` and `..`). Add concise OpenAPI `@Operation` / `@Tag` metadata if helpful.
- **Tests (Docker-free):** `GitHubControllerTest` (`@WebMvcTest(GitHubController.class)` with `@EnableConfigurationProperties(CorsProperties.class)` and `@MockitoBean GitHubDiscoveryService`):
  - Valid `GET /api/github/users/{username}/repositories` → `200`; rejects leading hyphen, trailing hyphen, consecutive hyphens (`--`), length `> 39`, invalid `page`/`perPage` → `400` (`VALIDATION_ERROR`).
  - Valid `POST /api/github/repositories/resolve` → `200`, blank URL → `400` (`VALIDATION_ERROR`), invalid URL exception → `400` (`INVALID_REPOSITORY_URL`).
  - Valid `GET /api/github/repositories/{owner}/{repo}/authors` → `200` (including repo names with `.`, `_`, `--`), rejects invalid `owner` (consecutive/leading/trailing hyphens, length `> 39`) and `repo` (`.`, `..`, length `> 100`), and asserts JSON has **no** `email` key.
  - `GitHubApiException` mappings (`404`, `429`, `502`, `504`) return Group 1 `ErrorResponse` JSON without internal leakage.
- **Verify:** `.\gradlew.bat test --tests "*GitHubControllerTest" --no-daemon`

---

### Task 7: Full Verification Run & Diff Review
- **Depends on:** Tasks 2–6
- **Files modified:** None
- **Verification commands:**
  1. From `backend/`, run all Group 2 Docker-free tests (including `ConfigurationPropertiesValidationTest` for the `ScanProperties.authorDiscoveryCommitLimit` cap):
     ```powershell
     .\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --tests "*GitHubUrlParserTest" --tests "*GitHubLinkHeaderParserTest" --tests "*RestClientGitHubClientTest" --tests "*GitHubDiscoveryServiceImplTest" --tests "*GitHubControllerTest" --no-daemon
     ```
  2. From `backend/`, run full test suite (note: `BackendApplicationTests` requires Docker):
     ```powershell
     .\gradlew.bat test --no-daemon
     ```
  3. From repo root, verify boundaries:
     ```powershell
     git status --short
     ```
     *Expected:*
     - **Implementation changes:** Only the backend files listed in Section 5 (Group 2 production files, Group 2 tests, and the narrowly scoped `ScanProperties` + `ConfigurationPropertiesValidationTest` edits).
     - **Planning documents (if present):** Any separately authorized changes to the Group 2 planning artifacts (`docs/specs/group-2-github-repository-discovery.md`, `docs/plans/group-2-github-repository-discovery.md`), which are not part of the backend implementation itself.
     - `backend/build.gradle`, `application.yaml`, `db/migration/` (still `.gitkeep`), `frontend/`, and all other Group 1 classes/docs remain untouched.
  4. **Diff hygiene & leakage checks (during implementation review):**
     - Inspect added/modified source files and tests for accidental GitHub token exposure (e.g., hardcoded tokens, `ghp_`, `github_pat_`, logging `Authorization` headers).
     - Confirm no author email addresses are exposed in `AuthorCandidateResponse`, controller payloads, or API response logs.

---

## 4. Compatibility Checks Summary

| Area | Verification Needed in Task 1 / Implementation |
| --- | --- |
| **`MockRestServiceServer` + `RestClient`** | Verify in Task 1 that `MockRestServiceServer.bindTo(builder)` preserves mock interception across `builder.clone().build()` for `Function<Duration, RestClient> restClientProvider` with zero new dependencies. |
| **HTTP timeout factory** | Standardized on `JdkClientHttpRequestFactory` (`java.net.http.HttpClient`); verify wiring in Task 1. |
| **Jackson 3 (`3.1.8`) + `@JsonProperty`** | Confirm `com.fasterxml.jackson.annotation.JsonProperty` maps GitHub snake_case JSON cleanly inside `RestClient`. |
| **Spring Framework 7 `HandlerMethodValidationException`** | Confirm `@WebMvcTest` returns `400` (`VALIDATION_ERROR`) for invalid `@PathVariable` / `@RequestParam` on `GitHubController` without class-level `@Validated`. |

---

## 5. Complete Expected File Change List (During Implementation)

*(Lists backend implementation files only. The Group 2 specification and implementation plan are planning artifacts maintained during planning/review and are not modified during implementation unless separately authorized.)*

### Created — Production
- `backend/src/main/java/org/example/backend/config/GitHubClientConfig.java`
- `backend/src/main/java/org/example/backend/controller/GitHubController.java`
- `backend/src/main/java/org/example/backend/exception/GitHubApiException.java`
- `backend/src/main/java/org/example/backend/model/enums/AuthorType.java`
- `backend/src/main/java/org/example/backend/model/dto/request/ResolveRepositoryRequest.java`
- `backend/src/main/java/org/example/backend/model/dto/response/RepositorySummaryResponse.java`
- `backend/src/main/java/org/example/backend/model/dto/response/RepositoryDetailsResponse.java`
- `backend/src/main/java/org/example/backend/model/dto/response/PagedRepositoriesResponse.java`
- `backend/src/main/java/org/example/backend/model/dto/response/AuthorCandidateResponse.java`
- `backend/src/main/java/org/example/backend/model/dto/response/AuthorDiscoveryResponse.java`
- `backend/src/main/java/org/example/backend/service/GitHubClient.java`
- `backend/src/main/java/org/example/backend/service/GitHubDiscoveryService.java`
- `backend/src/main/java/org/example/backend/service/impl/RestClientGitHubClient.java`
- `backend/src/main/java/org/example/backend/service/impl/GitHubDiscoveryServiceImpl.java`
- `backend/src/main/java/org/example/backend/util/GitHubUrlParser.java`
- `backend/src/main/java/org/example/backend/util/GitHubLinkHeaderParser.java`

### Created — Tests
- `backend/src/test/java/org/example/backend/util/GitHubUrlParserTest.java`
- `backend/src/test/java/org/example/backend/util/GitHubLinkHeaderParserTest.java`
- `backend/src/test/java/org/example/backend/service/impl/RestClientGitHubClientTest.java`
- `backend/src/test/java/org/example/backend/service/impl/GitHubDiscoveryServiceImplTest.java`
- `backend/src/test/java/org/example/backend/controller/GitHubControllerTest.java`

### Modified
- `backend/src/main/java/org/example/backend/config/ScanProperties.java` *(narrowly scoped: add `@Max(300)` to `authorDiscoveryCommitLimit` only)*
- `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java` *(add `authorDiscoveryCommitLimit` min/max/default tests)*

*(No changes to `backend/build.gradle`, `application.yaml`, `db/migration/`, `frontend/`, or any other Group 1 files.)*
