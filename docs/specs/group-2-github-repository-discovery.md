# Group 2 Specification: GitHub Repository Discovery and Author Selection

- **Phase:** Phase 1 (v1.0) — Group 2
- **Status:** Draft *(for human review — not yet approved)*
- **Date:** 2026-12-25
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Prerequisites / Baseline:** Group 1 Backend Foundation (`94f637d`, docs updated in `031166f`), Java 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Gradle wrapper 9.9.4, `project_context.md`.

---

## 1. Objective

Implement stateless public GitHub repository discovery, URL resolution, and author-candidate discovery, backed by a reusable `GitHubClient` shared with later groups (Group 3+ commit timeline and diff retrieval):

1. Configure a shared `RestClient` for the GitHub REST API using Group 1's `GitHubProperties` and `HttpProperties`.
2. Provide a reusable `GitHubClient` with bounded retries, rate-limit/`Retry-After` handling, pagination `Link` header parsing, and optional ETag (`If-None-Match` / `ETag` / `304 Not Modified`) support.
3. Discover public repositories owned by a GitHub username, including forks and archived repositories, sorted by most recently updated, with pagination.
4. Parse and resolve standard public GitHub repository URLs into the repository's stable numeric GitHub ID and actual `default_branch` (never hardcoded `main`).
5. Run a separate, on-demand author-discovery scan of up to 300 commits (maximum 3 pages of 100) on the repository's actual `default_branch`, excluding merge commits and keeping GitHub accounts strictly separate from unlinked Git commit authors.

### Explicit Non-Goals (Out of Scope)

- **No persistence:** No database tables, JPA entities, Spring Data repositories, or Flyway migrations (`backend/src/main/resources/db/migration/` stays `.gitkeep` only). **Group 3** owns the `repositories` and `commits` tables and persistence.
- **No normal timeline scan:** **Group 3** owns the 100-commit timeline ingestion and persistence flow.
- **No commit diff fetching, Tier 0/1 analysis, AI calls, CV bullet generation, verifier, or rate limiter.**
- **No PR metadata fetching, private repositories, or GitHub OAuth login.**
- **No Spring Retry dependency, no Redis, no separate ETag caching layer, and no background jobs/queues.**
- **No `owner/repo` bare shorthand URL support.**
- **No automatic author-discovery scan during repository resolution.**
- **No frontend changes.**
- **No modifications to Group 1 config classes (except adding `@Max(300)` on `ScanProperties.authorDiscoveryCommitLimit`), `ErrorResponse`, `ApiException`, `GlobalExceptionHandler`, `application.yaml`, or `backend/build.gradle`.**

---

## 2. Target Package Layout

Per `project_context.md` §10, all classes follow the existing layered packages under `backend/src/main/java/org/example/backend/` (no top-level `github` module package):

```text
org.example.backend/
├── config/
│   ├── GitHubClientConfig.java                 # RestClient bean for GitHub API (baseUrl, timeouts, default headers)
│   └── ScanProperties.java                     # Existing (updated: @Max(300) on authorDiscoveryCommitLimit)
├── controller/
│   └── GitHubController.java                   # REST endpoints under /api/github/** (NO class-level @Validated)
├── exception/
│   └── GitHubApiException.java                 # Thin subclass of ApiException for upstream/validation GitHub errors
├── model/
│   ├── dto/
│   │   ├── request/
│   │   │   └── ResolveRepositoryRequest.java   # Java record: @NotBlank url
│   │   └── response/
│   │       ├── AuthorCandidateResponse.java    # Java record: picker entry (no email exposed)
│   │       ├── AuthorDiscoveryResponse.java    # Java record: author-discovery scan result
│   │       ├── PagedRepositoriesResponse.java  # Java record: paginated owned public repos
│   │       ├── RepositoryDetailsResponse.java  # Java record: resolved repo metadata
│   │       └── RepositorySummaryResponse.java  # Java record: repo list item
│   └── enums/
│       └── AuthorType.java                     # GITHUB_ACCOUNT | UNLINKED_GIT_AUTHOR
├── service/
│   ├── GitHubClient.java                       # Reusable shared GitHub REST client interface + upstream payload records
│   ├── GitHubDiscoveryService.java             # Discovery, resolution, and author-discovery service interface
│   └── impl/
│       ├── RestClientGitHubClient.java         # RestClient implementation with bounded retry, Retry-After, Link & ETag support
│       └── GitHubDiscoveryServiceImpl.java     # Orchestrates URL parsing, repo discovery, and author discovery
└── util/
    ├── GitHubLinkHeaderParser.java             # Parses RFC 8288 Link header for rel="next"
    └── GitHubUrlParser.java                    # Strict parser for standard GitHub repository URLs
```

Test files under `backend/src/test/java/org/example/backend/`:

```text
org.example.backend/
├── util/
│   ├── GitHubUrlParserTest.java                # Docker-free unit tests
│   └── GitHubLinkHeaderParserTest.java         # Docker-free unit tests
├── service/impl/
│   ├── RestClientGitHubClientTest.java         # Docker-free MockRestServiceServer tests
│   └── GitHubDiscoveryServiceImplTest.java     # Docker-free unit tests (mocked GitHubClient)
└── controller/
    └── GitHubControllerTest.java               # Docker-free @WebMvcTest slice tests
```

---

## 3. Functional Requirements

- **FR-1 (Discover public owned repositories by username):**
  - Fetch public repositories owned by `{username}` from `GET /users/{username}/repos?type=owner&sort=updated&direction=desc&per_page={perPage}&page={page}`.
  - Defensively filter out any repository where `private` is `true` before returning results (because the backend uses an authenticated GitHub token, upstream responses must never leak private repositories). If a repository's `private` field is `null`/missing, treat the upstream payload as malformed (`502 Bad Gateway`, `GITHUB_UPSTREAM_ERROR`) — never assume unknown visibility means public.
  - Include **public forks** and **public archived** repositories.
  - Sort by most recently updated (`sort=updated`, `direction=desc`).
  - Support pagination via `page` (default `1`, `@Min(1)`) and `perPage` (default `30`, `@Min(1)`, `@Max(100)`) instead of silently truncating at the first 100 repositories.
  - Report whether another page exists (`hasNext`) based on GitHub's `Link` header (`rel="next"`), even if defensive filtering drops private items from the current page.

- **FR-2 (Strict repository URL parsing):**
  - Accept **only** standard HTTPS GitHub repository URLs:
    - `https://github.com/{owner}/{repo}`
    - Optional single trailing slash (`/`)
    - Optional `.git` suffix (e.g., `https://github.com/{owner}/{repo}.git` or `https://github.com/{owner}/{repo}.git/`)
  - Reject:
    - Non-`github.com` hosts
    - Non-HTTPS schemes (`http://`, `ftp://`, `git://`, `ssh://`) — only `https://` is accepted
    - Deep links (e.g., `/tree/main`, `/blob/...`, `/issues`, `/commits`)
    - Query parameters (`?...`)
    - Fragments (`#...`)
    - Bare `owner/repo` shorthand
    - Blank, malformed, or path-traversal (`.`, `..`) segments
    - Invalid `owner` or `repo` segments (validated against the shared constants in Section 4.4)
  - Normalize the extracted `repo` name by stripping a trailing `.git` suffix **before** applying repo segment validation. If stripping `.git` yields an empty string, `.`, or `..` (for example, `https://github.com/owner/.git`), reject the URL.

- **FR-3 (Resolve public repository metadata):**
  - Call `GET /repos/{owner}/{repo}` using the parsed owner and repo.
  - Validate required upstream fields: if `id` is missing/null or `<= 0`, `name`, `owner`, or `owner.login` is null/blank, or `private` (`isPrivate`) is `null`/missing, throw `GitHubApiException.upstreamError(...)` (`502 Bad Gateway`, `GITHUB_UPSTREAM_ERROR`). Do **not** fabricate missing values or assume unknown visibility means public.
  - Return the repository's **stable numeric GitHub repository ID** (`id`), canonical `owner`, canonical `name`, `fullName` (`null` if absent), **actual `default_branch`** (`null` if upstream omits it or returns blank — never hardcoded `main` or `master`), `htmlUrl`, `description`, `language`, `isFork`, `isArchived`, and `updatedAt` (nullable metadata passed through as `null` when absent).
  - Do **not** trigger the author-discovery scan during repository resolution.
  - Reject private repositories if GitHub ever returns `private: true` (map to `404` without leaking private details).

- **FR-4 (Separate author-discovery scan):**
  - Triggered **only** when the frontend explicitly requests author candidates for a repository.
  - Always resolve repository metadata server-side via `GET /repos/{owner}/{repo}` to obtain the authoritative `default_branch` (no `branch` query parameter).
  - **Null or blank `default_branch`:** If the resolved repository has a `null` or blank `default_branch` (e.g., an empty or uninitialized repository), return an empty `AuthorDiscoveryResponse` (`defaultBranch: null`, `scannedCommits: 0`, `excludedMergeCommits: 0`, `truncated: false`, `authors: []`) **without** calling `listCommits`.
  - Otherwise, fetch commits on that `default_branch` via `GET /repos/{owner}/{repo}/commits?sha={defaultBranch}&per_page=100&page={page}`.
  - Respect `ScanProperties.authorDiscoveryCommitLimit()` (default `300`, enforced by configuration validation: `@Min(1)` and `@Max(300)` — maximum **3 pages of 100 commits**; generally `maxPages = ceil(limit / 100)`).
  - Process at most `authorDiscoveryCommitLimit` commits total (`remaining = limit - scannedCommits`).
  - Stop pagination as soon as **any** of the following holds:
    - No `rel="next"` link is present in the `Link` header.
    - The returned page is empty.
    - The configured commit limit (`authorDiscoveryCommitLimit`) or maximum page count is reached.
  - **`truncated` semantics:** Set `truncated = true` if either:
    1. The final fetched page contains more commits than the remaining limit (`pageCommits.size() > remaining` — including when `authorDiscoveryCommitLimit` is not a multiple of `100`), **or**
    2. The configured limit is reached (`scannedCommits == authorDiscoveryCommitLimit`) and the response's `Link` header still contains `rel="next"`.
    Otherwise, set `truncated = false`.
  - **Merge commits & missing `parents`:**
    - Exclude merge commits (`parents.size() > 1`) from author candidates and count them in `excludedMergeCommits`.
    - Normal commits (`parents.size() == 1`) and initial commits (`parents.size() == 0`) are included.
    - If a commit element in the page is `null` or its `parents` field is `null` (missing/malformed upstream data), do **not** fabricate `0` parents; exclude it from author candidates (and log a warning server-side).

- **FR-5 (Author identity separation & deduplication):**
  - GitHub `author.login` and Git commit `commit.author.name` / `commit.author.email` are **distinct identities**. Never assume a Git commit author name equals a GitHub login.
  - For each included non-merge commit:
    - **Linked GitHub account** (`commit.author != null && commit.author.login() != null && !login.isBlank()`):
      - `type = AuthorType.GITHUB_ACCOUNT`
      - Deduplicate using namespaced key `github:{lowercaseLogin}`.
      - Preserve canonical `login` casing from the first occurrence.
      - `displayName` is always the canonical GitHub `login` (never substituted with `commit.author.name`).
    - **Unlinked Git commit author** (`author == null` or `author.login()` is null/blank):
      - `type = AuthorType.UNLINKED_GIT_AUTHOR`
      - `login = null`
      - Normalize `name` by trimming and collapsing consecutive whitespace to a single space (treat blank as missing); normalize `email` by trimming and lowercasing (treat blank as missing).
      - Handle all four combinations of `name` and `email` using **namespaced deduplication keys** (including when `commit.commit()` or `commit.commit().author()` is `null`):
        1. **Neither name nor email:** Deduplicate all such commits into **one** candidate with key `unknown:` and `displayName = "Unknown author"`.
        2. **Email present, name missing:** Deduplicate by `email:{normalizedEmail}`; `displayName = "Unknown author"` (do **not** expose the email address as `displayName`).
        3. **Name present, email missing:** Deduplicate by `name:{normalizedName}` (lowercased normalized `name`); `displayName =` normalized `name`.
        4. **Both name and email present:** Deduplicate by `email:{normalizedEmail}`; `displayName =` normalized `name`.
      - **Multiple commits sharing the same normalized email with different names:** Preserve the exact commit traversal order returned by GitHub (pages `1..N`, array order within each page) and use the **first-seen non-blank normalized name** as `displayName` for that `email:{normalizedEmail}` candidate (if an earlier commit with that email had a blank name and a later commit has a non-blank name, promote the first-seen non-blank name deterministically).
      - **Privacy rule:** Do **not** expose raw `email` addresses in public API responses (`AuthorCandidateResponse`).
  - Increment `commitCount` for each deduplicated candidate.
  - Sort candidates deterministically (`GITHUB_ACCOUNT` entries first, then descending `commitCount`, then case-insensitive `displayName`).

- **FR-6 (Shared, reusable `GitHubClient`):**
  - Reusable by Group 3+ without redesigning its HTTP/retry/ETag infrastructure.
  - Uses Group 1's `GitHubProperties` (`baseUrl`, `token`, `connectTimeoutMs`, `readTimeoutMs`) and `HttpProperties` (`maxRetries`).
  - Sends `Authorization: Bearer <token>`, `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`, and a `User-Agent` header on every request to `GitHubProperties.baseUrl()`.
  - **Off-host authorization leakage prevention:**
    - Never send the `Authorization` header (or `GITHUB_TOKEN`) to any URL whose origin (scheme, host, and effective port) does not match `GitHubProperties.baseUrl()`.
    - Pagination requests **must** be constructed from validated `(username/owner, repo, branch, page, perPage)` values rather than blindly following arbitrary `Link` header URLs.
    - If a supplied URL (such as a `Link` header `rel="next"` URL) is ever followed directly, validate that its origin matches `GitHubProperties.baseUrl()` before issuing the request; reject off-host URLs immediately with `502 Bad Gateway` (`GITHUB_UPSTREAM_ERROR`) without sending credentials.
  - Exposes typed response wrapper `GitHubClient.GitHubResponse<T>` containing:
    - `body` (`T`, nullable on `304 Not Modified`)
    - `etag` (`String`, nullable)
    - `notModified` (`boolean`)
    - `nextPageUrl` (`String`, nullable — parsed from `Link` header `rel="next"`)
  - Accepts optional `ifNoneMatch` parameter on `GET` methods so callers can pass a previously stored ETag and handle `304 Not Modified` without introducing a separate ETag cache in Group 2.
  - Never logs `Authorization` headers or the `GITHUB_TOKEN` value.

---

## 4. API Endpoints & Contracts

All endpoints are served under `/api/github` (covered by `CorsConfig`'s `/api/**` mapping) and documented automatically by SpringDoc OpenAPI.

**Controller validation rule:** Do **not** put `@Validated` at class level on `GitHubController` so parameter validation flows through Spring Framework 7's `HandlerMethodValidationException` (`400 Bad Request`, `code: "VALIDATION_ERROR"`).

All request and response DTOs use **Java `record`s**, consistent with Group 1's `config/*Properties.java`.

### 4.1 `GET /api/github/users/{username}/repositories`

Discover public owned repositories for a GitHub username (sorted by most recently updated, paginated).

- **Path parameter:**
  - `username` (`String`): `@NotBlank`, `@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)`, `@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)` (1–39 chars, alphanumeric or single internal hyphens; rejects leading, trailing, and consecutive hyphens `--`).
- **Query parameters:**
  - `page` (`int`, default `1`): `@Min(1)`
  - `perPage` (`int`, default `30`): `@Min(1) @Max(100)`
- **Response (`200 OK`):** `PagedRepositoriesResponse`

```json
{
  "username": "octocat",
  "page": 1,
  "perPage": 30,
  "hasNext": true,
  "repositories": [
    {
      "githubRepoId": 1296269,
      "owner": "octocat",
      "name": "Hello-World",
      "fullName": "octocat/Hello-World",
      "defaultBranch": "master",
      "htmlUrl": "https://github.com/octocat/Hello-World",
      "description": "My first repository on GitHub!",
      "language": "Java",
      "isFork": false,
      "isArchived": false,
      "updatedAt": "2026-12-20T08:15:30Z"
    }
  ]
}
```

### 4.2 `POST /api/github/repositories/resolve`

Validate/parse a public GitHub repository URL and return authoritative metadata from GitHub. Does **not** run author discovery.

- **Request body:** `ResolveRepositoryRequest`

```java
public record ResolveRepositoryRequest(
    @NotBlank(message = "Repository URL is required")
    String url
) {}
```

- **Response (`200 OK`):** `RepositoryDetailsResponse`

```json
{
  "githubRepoId": 1296269,
  "owner": "octocat",
  "name": "Hello-World",
  "fullName": "octocat/Hello-World",
  "defaultBranch": "master",
  "htmlUrl": "https://github.com/octocat/Hello-World",
  "description": "My first repository on GitHub!",
  "language": "Java",
  "isFork": false,
  "isArchived": false,
  "updatedAt": "2026-12-20T08:15:30Z"
}
```

### 4.3 `GET /api/github/repositories/{owner}/{repo}/authors`

Run the separate author-discovery scan on the repository's actual `default_branch` (up to 300 commits / max 3 pages of 100), excluding merge commits.

- **Path parameters:**
  - `owner` (`String`): `@NotBlank`, `@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)`, `@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)` (same rules as `username`).
  - `repo` (`String`): `@NotBlank`, `@Size(max = GitHubUrlParser.REPO_MAX_LENGTH)`, `@Pattern(regexp = GitHubUrlParser.REPO_REGEX)` (1–100 chars of `A-Z`, `a-z`, `0-9`, `.`, `_`, `-`; allows valid names like `my.repo_v2-beta` or `foo--bar`, rejects `.` and `..`).
- **No `branch` query parameter:** The server always resolves the authoritative `default_branch` via `GET /repos/{owner}/{repo}`.
- **Response (`200 OK`):** `AuthorDiscoveryResponse`

```json
{
  "owner": "octocat",
  "repo": "Hello-World",
  "defaultBranch": "master",
  "scannedCommits": 142,
  "excludedMergeCommits": 18,
  "truncated": false,
  "authors": [
    {
      "type": "GITHUB_ACCOUNT",
      "login": "octocat",
      "displayName": "octocat",
      "commitCount": 110
    },
    {
      "type": "UNLINKED_GIT_AUTHOR",
      "login": null,
      "displayName": "Jane Developer",
      "commitCount": 14
    }
  ]
}
```

- **Note on `AuthorCandidateResponse`:**
  - Does **not** contain an `email` field.
  - `login` is populated for `GITHUB_ACCOUNT` and `null` for `UNLINKED_GIT_AUTHOR`.
  - `displayName` for `GITHUB_ACCOUNT` is always its `login`. For `UNLINKED_GIT_AUTHOR`, `displayName` is the normalized commit author name, or `"Unknown author"` when name is missing.
  - `scannedCommits` counts commits inspected (up to `authorDiscoveryCommitLimit`), including skipped merge commits; `excludedMergeCommits` counts merge commits skipped during that scan.
  - `truncated` is `true` when the final fetched page has more commits than the remaining limit **or** the limit is reached while `rel="next"` remains.
  - For repositories with a `null`/blank `default_branch` or empty commit history (`409 Conflict`), returns `200 OK` with `scannedCommits: 0`, `excludedMergeCommits: 0`, `truncated: false`, and `authors: []` (`defaultBranch` is `null` when upstream omits it).

### 4.4 Shared Parameter Validation Constants

Defined once in `GitHubUrlParser` and reused identically by `GitHubController`:

| Constant | Value | Applies To |
| --- | --- | --- |
| `USERNAME_OR_OWNER_MAX_LENGTH` | `39` | `username`, `owner` |
| `USERNAME_OR_OWNER_REGEX` | `^(?!.*--)[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$` | `username`, `owner` |
| `REPO_MAX_LENGTH` | `100` | `repo` *(after stripping optional `.git` in URLs)* |
| `REPO_REGEX` | `^(?!(?:\.|\.\.)$)[A-Za-z0-9._-]{1,100}$` | `repo` *(after stripping optional `.git` in URLs)* |

`RepositorySummaryResponse` and `RepositoryDetailsResponse` are intentionally kept as **separate** Java `record`s so future summary and detail contracts can evolve independently.

---

## 5. GitHub API Integration, Retries, Rate Limits & ETag

### 5.1 GitHub REST Endpoints Used

| Purpose | GitHub Endpoint | Query Parameters |
| --- | --- | --- |
| Discover owned public repos | `GET /users/{username}/repos` | `type=owner`, `sort=updated`, `direction=desc`, `per_page={perPage}`, `page={page}` |
| Resolve repo metadata | `GET /repos/{owner}/{repo}` | *(none)* |
| Author-discovery scan | `GET /repos/{owner}/{repo}/commits` | `sha={defaultBranch}`, `per_page=100`, `page={page}` |

### 5.2 Shared `GitHubClient` Contract

```java
public interface GitHubClient {

    GitHubResponse<List<GitHubRepository>> listUserRepositories(
            String username, int page, int perPage, String ifNoneMatch);

    GitHubResponse<GitHubRepository> getRepository(
            String owner, String repo, String ifNoneMatch);

    GitHubResponse<List<GitHubCommit>> listCommits(
            String owner, String repo, String branch, int page, int perPage, String ifNoneMatch);

    record GitHubResponse<T>(
            T body,
            String etag,
            boolean notModified,
            String nextPageUrl
    ) {}

    record GitHubRepository(
            Long id,
            String name,
            @JsonProperty("full_name") String fullName,
            GitHubUser owner,
            @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("html_url") String htmlUrl,
            String description,
            String language,
            boolean fork,
            boolean archived,
            @JsonProperty("private") Boolean isPrivate,
            @JsonProperty("updated_at") Instant updatedAt
    ) {}

    record GitHubUser(String login) {}

    record GitHubCommit(
            String sha,
            GitHubUser author,
            GitHubCommitDetail commit,
            List<GitHubCommitParent> parents
    ) {}

    record GitHubCommitDetail(GitHubCommitAuthor author) {}

    record GitHubCommitAuthor(String name, String email) {}

    record GitHubCommitParent(String sha) {}
}
```

- Upstream snake_case JSON fields (`full_name`, `default_branch`, `html_url`, `private`, `updated_at`) are mapped via `@JsonProperty` from `com.fasterxml.jackson.annotation` *(exact behavior with Jackson 3 in Spring Boot 4.2.0 to be verified in Plan Task 1)*.
- Overload convenience methods (without `ifNoneMatch`) may be provided as `default` methods on `GitHubClient` passing `null` so callers don't have to pass `null` everywhere.
- **Group 3 extensibility:** Group 3 can add `getCommit(owner, repo, sha, ifNoneMatch)` (and filtered `listCommits(..., authorLogin, ...)`) directly onto `GitHubClient` reusing the exact same `RestClient`, retry/backoff loop, rate-limit parser, `Link` parser, and `GitHubResponse<T>`.

### 5.3 Retry, Backoff & Overall Time Budget Policy

No `spring-retry` dependency is allowed. `RestClientGitHubClient` implements a small, bounded retry loop honoring both `HttpProperties.maxRetries()` (`maxAttempts = 1 + maxRetries`) and `HttpProperties.analyzeTimeBudgetMs()` (overall deadline, default `30_000ms`):

- **Retryable responses:**
  - HTTP `429 Too Many Requests`
  - HTTP `502 Bad Gateway`
  - HTTP `503 Service Unavailable`
  - HTTP `504 Gateway Timeout`
  - HTTP `403 Forbidden` **only** when it represents a rate limit (`X-RateLimit-Remaining: 0` or `Retry-After` header is present)
- **Non-retryable responses (fail immediately):**
  - HTTP `409 Conflict` on commit-listing (`GET /repos/{owner}/{repo}/commits`) must be handled **before** generic `4xx` / client-error mapping so empty-repository handling returns an empty author list instead of a generic client error.
  - HTTP `400`, `401`, `404`, `422` (and `409` on non-commit endpoints)
  - Non-rate-limit HTTP `403`
  - Other `4xx` responses
  - Other unexpected `5xx` responses (e.g., `500`, `501`, `505`)
- **Upstream JSON / deserialization failures:**
  - Translate invalid/malformed JSON and upstream deserialization failures (e.g., Jackson/message-conversion exceptions thrown by `RestClient` such as `HttpMessageConversionException`, `RestClientException` wrapping a JSON parsing/mapping failure, or `UnknownContentTypeException`) into `GitHubApiException.upstreamError(...)` (`502 Bad Gateway`, `GITHUB_UPSTREAM_ERROR`) with safe message `"GitHub API returned an invalid response"`.
  - Never expose raw response bodies, JSON fragments, parser exception messages, or tokens to API clients (log server-side only without headers/tokens).
- **Per-attempt timeout enforcement within overall budget:**
  1. Compute request deadline at operation entry: `deadline = clock.instant().plusMillis(httpProperties.analyzeTimeBudgetMs())`.
  2. Before **each** HTTP attempt, compute `remainingBudgetMs = Duration.between(clock.instant(), deadline).toMillis()`. If `remainingBudgetMs <= 0`, fail fast immediately with `504 Gateway Timeout` (`GITHUB_TIMEOUT`) without issuing the request.
  3. Cap the per-attempt read/request timeout to `effectiveTimeoutMs = Math.min(gitHubProperties.readTimeoutMs(), remainingBudgetMs)` so a single HTTP call cannot outlive the remaining overall budget.
  4. Apply `effectiveTimeoutMs` via a lightweight per-attempt `JdkClientHttpRequestFactory` wrapping the shared `java.net.http.HttpClient` (preserving connection pooling). Note: `HttpClient.connectTimeout` is immutable once built and is initialized to `Math.min(gitHubProperties.connectTimeoutMs(), httpProperties.analyzeTimeBudgetMs())`; Java 21's per-request `HttpRequest.timeout(...)` (set by `JdkClientHttpRequestFactory.setReadTimeout(...)`) bounds the overall HTTP exchange duration for that attempt.
- **Wait time calculation & overall budget:**
  1. If `Retry-After` header is present, parse delta-seconds (or HTTP-date relative to `clock.instant()`).
  2. Else if rate-limit `403` and `X-RateLimit-Reset` header is present, compute `resetEpochSeconds - clock.instant().getEpochSecond()`.
  3. Else use bounded exponential backoff (`250ms * 2^(attempt - 1)`).
  4. **Maximum individual retry wait:** `5_000ms` (`5s`). If `Retry-After` or `X-RateLimit-Reset` requests more than `5s`, fail immediately with `429` (`GITHUB_RATE_LIMITED`).
  5. **Overall budget enforcement:** Before sleeping, compute `remainingBudgetMs = Duration.between(clock.instant(), deadline).toMillis()`. If `waitMs > remainingBudgetMs` or `remainingBudgetMs <= 0` (overall request deadline exhausted), fail immediately with **`504` (`GITHUB_TIMEOUT`)**, regardless of whether the preceding retryable response was `429`, `502`, `503`, `504`, or rate-limit `403`. Also fail immediately with `504` (`GITHUB_TIMEOUT`) if the deadline is already exceeded after an attempt.
  6. **Retries exhausted with time remaining:** Map the error according to the final upstream response (`429`/rate-limit `403` → `429 GITHUB_RATE_LIMITED`; `502`/`503`/`504` → `502 GITHUB_UPSTREAM_ERROR`).
  7. Restore thread interrupt status (`Thread.currentThread().interrupt()`) if sleep is interrupted.
- **Testability:** Inject `Clock`, sleeper (`LongConsumer`), and a timeout-aware request factory / `RestClient` provider so unit tests verify retry counts, per-wait cap, per-attempt timeout capping, and overall budget exhaustion deterministically without sleeping in real time.

### 5.4 Upstream HTTP Client Configuration

`GitHubClientConfig` configures a shared Java 21 `java.net.http.HttpClient` bean (with `connectTimeout` set to `Math.min(gitHubProperties.connectTimeoutMs(), httpProperties.analyzeTimeBudgetMs())`) and a base `RestClient.Builder` (with `baseUrl`, `Authorization: Bearer <token>`, `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`, and `User-Agent: git-to-cv`). `RestClientGitHubClient` applies a per-attempt `JdkClientHttpRequestFactory` (`setReadTimeout(Duration.ofMillis(effectiveTimeoutMs))`) on top of that shared `HttpClient` so every attempt stays constrained by the remaining request deadline while reusing the connection pool.

### 5.5 ETag Handling

- When `ifNoneMatch` is non-blank, send `If-None-Match: <etag>`.
- On HTTP `304 Not Modified`, return `GitHubResponse(null, responseEtagOrInput, true, null)` without retrying or treating it as an error.
- On HTTP `200 OK`, capture the response `ETag` header (if present) on `GitHubResponse.etag()`.
- Group 2 does **not** add any in-memory or database ETag cache.

---

## 6. Error Handling & Status Mapping

All errors flow through Group 1's `GlobalExceptionHandler` and return `ErrorResponse` JSON without leaking tokens, stack traces, or raw upstream response bodies.

`GitHubApiException extends ApiException` provides clean factory methods or constructors carrying `(HttpStatus, String code, String message[, Throwable cause])`.

| Condition / Upstream GitHub Status | Returned HTTP Status | `ErrorResponse.code` | Safe Message |
| --- | --- | --- | --- |
| Invalid repo URL format / rejected host / deep link / query / fragment / shorthand | `400 Bad Request` | `INVALID_REPOSITORY_URL` | Concise reason (e.g., `"Only standard public GitHub repository URLs are supported"`) |
| Invalid `username` / `owner` / `repo` / `page` / `perPage` | `400 Bad Request` | `VALIDATION_ERROR` | Handled by `GlobalExceptionHandler` (`HandlerMethodValidationException`) |
| GitHub `404 Not Found` (user/repo missing or inaccessible) | `404 Not Found` | `GITHUB_RESOURCE_NOT_FOUND` | `"GitHub user or repository was not found"` |
| GitHub returns `private: true` | `404 Not Found` | `GITHUB_RESOURCE_NOT_FOUND` | `"GitHub user or repository was not found"` |
| GitHub `401 Unauthorized` (bad/expired backend token) | `502 Bad Gateway` | `GITHUB_AUTH_ERROR` | `"GitHub API authentication failed"` *(never mention token value)* |
| GitHub `403 Forbidden` (non-rate-limit) | `403 Forbidden` | `GITHUB_ACCESS_FORBIDDEN` | `"Access to the GitHub resource is forbidden"` |
| GitHub `429` or rate-limit `403` (retries exhausted with time remaining, or server-requested retry wait exceeds `5s`) | `429 Too Many Requests` | `GITHUB_RATE_LIMITED` | `"GitHub API rate limit exceeded. Please try again later."` |
| GitHub `502`/`503`/`504` (retries exhausted with time remaining) or other `5xx` | `502 Bad Gateway` | `GITHUB_UPSTREAM_ERROR` | `"GitHub API is temporarily unavailable"` |
| Malformed upstream payload (null body on `200`, invalid JSON, deserialization failure, missing/invalid repo `id`, `name`, `owner.login`, or `private`) | `502 Bad Gateway` | `GITHUB_UPSTREAM_ERROR` | `"GitHub API returned an invalid response"` |
| GitHub connection/read timeout (`ResourceAccessException`) or overall request deadline exhausted (regardless of preceding retryable status) | `504 Gateway Timeout` | `GITHUB_TIMEOUT` | `"GitHub API request timed out"` |
| GitHub `409 Conflict` (empty repository with no commits) | `200 OK` *(author discovery)* | *(N/A)* | Return empty `authors: []`, `scannedCommits: 0`, `excludedMergeCommits: 0`, `truncated: false` |
| Resolved repository has `null` or blank `default_branch` | `200 OK` *(author discovery)* | *(N/A)* | Return empty `authors: []`, `defaultBranch: null`, `scannedCommits: 0`, `excludedMergeCommits: 0`, `truncated: false` without calling `/commits` |

*(Handling GitHub's `409 Conflict` on empty repositories for `/commits` avoids failing author discovery when a newly created public repository has zero commits.)*

---

## 7. Testing Requirements

All Group 2 tests must be **Docker-free and MySQL-free** (no Testcontainers needed since Group 2 is stateless).

1. **`GitHubUrlParserTest`** (unit):
   - Accepts `https://github.com/owner/repo`, trailing `/`, `.git`, `.git/`, and valid repo names containing `.`, `_`, or `--`.
   - Rejects `http://github.com/owner/repo`, `https://gitlab.com/owner/repo`, `https://github.com/owner/repo/tree/main`, `https://github.com/owner/repo?tab=readme`, `https://github.com/owner/repo#section`, `owner/repo`, blank/null, path-traversal segments (`.`, `..`), `https://github.com/owner/.git` (and `https://github.com/owner/.git/` — empty repo name after stripping `.git`), and invalid owner names (leading hyphen, trailing hyphen, consecutive hyphens `--`, length `> 39`) or repo names (length `> 100`).
2. **`GitHubLinkHeaderParserTest`** (unit):
   - Extracts `rel="next"` URL when multiple links (`prev`, `next`, `last`) are present.
   - Returns `null` when `Link` header is absent, blank, or has no `rel="next"`.
3. **`RestClientGitHubClientTest`** (unit, Spring `MockRestServiceServer` — no new dependencies):
   - Verifies `Authorization`, `Accept`, `X-GitHub-Api-Version`, and `User-Agent` headers.
   - Verifies `listUserRepositories` query params (`type=owner`, `sort=updated`, `direction=desc`, `per_page`, `page`).
   - Verifies `@JsonProperty("private")` deserializes `"private": true` → `Boolean.TRUE`, `"private": false` → `Boolean.FALSE`, and missing/`null` `"private"` → `null`.
   - Verifies `Link` header `rel="next"` extraction and `ETag` / `If-None-Match` / `304 Not Modified`.
   - Verifies retries on `429`, `502`, `503`, `504`, and rate-limit `403` up to `HttpProperties.maxRetries()`, including `Retry-After` and `X-RateLimit-Reset` handling.
   - Verifies wait > `5s` fails immediately with `429` (`GITHUB_RATE_LIMITED`).
   - Verifies overall request deadline exhaustion (`HttpProperties.analyzeTimeBudgetMs()`) returns `504` (`GITHUB_TIMEOUT`) regardless of preceding retryable status (`429`, `502`, `503`, `504`, rate-limit `403`), and verifies per-attempt read timeout is capped to `Math.min(readTimeoutMs, remainingBudgetMs)`.
   - Verifies retries exhausted **with time remaining** map according to the final upstream response (`429`/rate-limit `403` → `429 GITHUB_RATE_LIMITED`; `502`/`503`/`504` → `502 GITHUB_UPSTREAM_ERROR`).
   - Verifies **no retries** on `400`, `401`, non-rate-limit `403`, `404`, `409`, `422`, and unexpected `500`.
   - Verifies timeout / `ResourceAccessException` maps to `504` (`GITHUB_TIMEOUT`).
   - Verifies `null` response body on `200 OK`, invalid/truncated JSON, and deserialization type mismatches map to `502` (`GITHUB_UPSTREAM_ERROR`) with no raw response body, parser details, or internal exception messages leaked.
   - Verifies `409 Conflict` on commit-listing is handled **before** generic `4xx` client-error mapping (regression test ensuring empty-repository handling is preserved).
   - Verifies off-host authorization leakage prevention: pagination requests are built from validated parameters against `GitHubProperties.baseUrl()`, and any off-host `Link`/supplied URL (different scheme, host, or port) is rejected with `502` (`GITHUB_UPSTREAM_ERROR`) without sending `Authorization` or issuing a request.
   - Verifies `GITHUB_TOKEN` never appears in exception messages.
4. **`GitHubDiscoveryServiceImplTest`** (unit, mocked `GitHubClient`):
   - Discovers owned public repos including forks/archived, defensively filters out `private: true` repos, rejects `private: null` with `502` (`GITHUB_UPSTREAM_ERROR`), and preserves `hasNext` from `nextPageUrl`.
   - Resolves repo URL returning stable numeric `githubRepoId` and non-`main` `defaultBranch`; preserves `null` `defaultBranch` without fabricating a value; rejects malformed repo payload (missing/invalid `id`, `name`, `owner.login`, or `private: null`) with `502`; rejects `private: true` with `404`.
   - Author discovery with `null` or blank `default_branch` returns empty `AuthorDiscoveryResponse` **without** calling `listCommits`.
   - Author discovery stops at 3 pages / 300 commits (`authorDiscoveryCommitLimit`) and sets `truncated = true` when `nextPageUrl` remains.
   - Author discovery with non-multiple-of-100 limit (e.g., `250`) stops at `250` commits and sets `truncated = true` when the final page contains more commits than remaining limit.
   - Author discovery stops early when `nextPageUrl` is `null` or page is empty.
   - Excludes merge commits (`parents.size() > 1`) and commits with missing/`null` `parents` without fabricating `0` parents; includes normal (`1`) and initial (`0`) commits.
   - Separates `GITHUB_ACCOUNT` (`author.login`, `displayName = login`) from `UNLINKED_GIT_AUTHOR` (`commit.author.name`/`email`), never merges an unlinked name into a matching login.
   - Tests all four unlinked author record combinations:
     - Neither name nor email (multiple commits collapse into one `unknown:` / `"Unknown author"` candidate).
     - Email present, name missing (deduplicated by `email:{normalizedEmail}`; `displayName = "Unknown author"`, no email leaked).
     - Name present, email missing (deduplicated by `name:{normalizedName}`; `displayName =` normalized name).
     - Both name and email present (deduplicated by `email:{normalizedEmail}`; `displayName =` normalized name, no email leaked).
   - Verifies deduplication key collision prevention: an email-only author whose normalized email is `alex` (`email:alex`) is **not** merged with a name-only author whose normalized name is `alex` (`name:alex`), and neither collides with a linked account `github:alex`.
   - Verifies deterministic `displayName` selection when multiple commits share the same normalized email with different names (first-seen non-blank normalized name wins in commit traversal order, including when an earlier commit has a blank name and a later commit has a non-blank name).
   - Handles missing `commit.commit()` / `commit.commit().author()` safely (linked account still uses `login`; unlinked falls into `"Unknown author"`).
   - Handles empty repository (`409`) returning empty author list.
5. **`GitHubControllerTest`** (`@WebMvcTest` with `@EnableConfigurationProperties(CorsProperties.class)`, Docker-free):
   - `GET /api/github/users/{username}/repositories` returns `200` with paginated payload; rejects blank, leading hyphen, trailing hyphen, consecutive hyphens (`--`), length `> 39`, invalid `page`/`perPage` with `400` (`VALIDATION_ERROR`).
   - `POST /api/github/repositories/resolve` returns `200`; blank/invalid URL returns `400` (`VALIDATION_ERROR` / `INVALID_REPOSITORY_URL`).
   - `GET /api/github/repositories/{owner}/{repo}/authors` returns `200` with valid names (including repo names with `.`, `_`, `--`), rejects invalid `owner`/`repo` (including length `> 100`, `.`, `..`, consecutive hyphens in `owner`), and verifies no `email` property is serialized in JSON.
   - Maps `GitHubApiException` (`404`, `429`, `502`, `504`) to Group 1 `ErrorResponse` JSON.
6. **`ConfigurationPropertiesValidationTest`** (existing, Docker-free):
   - Verifies `ScanProperties.authorDiscoveryCommitLimit` accepts `1` and `300`, defaults to `300`, and rejects `0` and `301`.

---

## 8. Acceptance Criteria

- [ ] No database tables, entities, repositories, or Flyway migrations are added (`db/migration/` remains `.gitkeep` only).
- [ ] No new dependencies are added to `backend/build.gradle` (no `spring-retry`, no WireMock/MockWebServer).
- [ ] `ScanProperties.authorDiscoveryCommitLimit` enforces `@Min(1)` and `@Max(300)` (default `300`) via configuration validation.
- [ ] `GitHubClientConfig` configures a shared `java.net.http.HttpClient` (`connectTimeout` capped to `analyzeTimeBudgetMs`) and `RestClient.Builder`; `RestClientGitHubClient` constrains every HTTP attempt's read/request timeout to `Math.min(readTimeoutMs, remainingBudgetMs)` using a per-attempt `JdkClientHttpRequestFactory`.
- [ ] `GitHubClient` supports `If-None-Match` / `ETag` / `304 Not Modified`, `Link` `rel="next"` parsing, never sends `Authorization` headers outside `GitHubProperties.baseUrl()` (pagination uses validated parameters and any supplied URL is origin-validated), and implements bounded retries (`HttpProperties.maxRetries()`) on `429`, `502`, `503`, `504`, and rate-limit `403`, failing with `429 GITHUB_RATE_LIMITED` when server-requested retry wait exceeds `5s`, `504 GITHUB_TIMEOUT` when the overall `HttpProperties.analyzeTimeBudgetMs()` deadline is exhausted, and mapping according to the final upstream response when retries are exhausted with time remaining.
- [ ] `GitHubClient` translates `null` bodies, malformed JSON, and deserialization failures into `502` (`GITHUB_UPSTREAM_ERROR`) without exposing raw response bodies, parser details, or `GITHUB_TOKEN`.
- [ ] `GitHubClient` does **not** retry `400`, `401`, non-rate-limit `403`, `404`, `409`, `422`, or other unexpected `5xx` (e.g., `500`).
- [ ] `GitHubRepository.isPrivate` uses `@JsonProperty("private") Boolean`, and missing/`null` visibility fails with `502` (`GITHUB_UPSTREAM_ERROR`) — never assumed public.
- [ ] `GitHubUrlParser` accepts only `https://github.com/{owner}/{repo}` URLs with optional trailing slash and `.git` suffix (rejecting `http://`, unrelated hosts, deep links, query params, fragments, bare `owner/repo`, `.`/`..`, and invalid `owner`/`repo` segments using shared constants).
- [ ] Parameter validation enforces consistent regex and max lengths across `username` (`39`, no leading/trailing/consecutive hyphens), `owner` (`39`, same rule), and `repo` (`100`, `[A-Za-z0-9._-]`, rejecting `.` and `..`).
- [ ] Username repository discovery sends `type=owner`, `sort=updated`, `direction=desc`, `per_page`, and `page`, defensively filters out `private: true` repos, rejects `private: null` with `502`, returns public owned repos including forks and archived repos, and reports `hasNext` from `Link` `rel="next"`.
- [ ] Repository resolution returns the stable numeric `githubRepoId` and actual `default_branch` (`null` if upstream omits it — never fabricated), rejects malformed upstream repo payloads with `502`, and does not trigger author discovery.
- [ ] Author discovery always resolves `default_branch` server-side (no `branch` query param), returns an empty result without calling `/commits` when `default_branch` is `null`/blank or on `409`, enforces `ScanProperties.authorDiscoveryCommitLimit()` (default `300`, max `300`, max 3 pages of 100), sets `truncated = true` accurately for non-multiple-of-100 limits, excludes merge commits and commits with missing `parents`, uses namespaced deduplication keys (`github:{lowercaseLogin}`, `unknown:`, `email:{normalizedEmail}`, `name:{normalizedName}`), keeps `GITHUB_ACCOUNT` (`displayName = login`) separate from `UNLINKED_GIT_AUTHOR`, and never exposes emails in API responses.
- [ ] All Group 2 DTOs are Java `record`s.
- [ ] `GitHubController` has **no** class-level `@Validated`, and all error responses follow Group 1's `ErrorResponse` contract.
- [ ] All Group 2 tests run and pass without Docker or MySQL.
- [ ] `frontend/`, Group 1 docs, and existing Group 1 configuration/exception files remain untouched.

---

## 9. Resolved Decisions

All seven review questions are resolved:

1. **HTTP test support:** Use Spring's built-in `MockRestServiceServer.bindTo(restClientBuilder)` from existing test dependencies — no new dependencies added to `backend/build.gradle`. *(Verify exact import/compilation in Task 1.)*
2. **HTTP timeout request factory:** Use `JdkClientHttpRequestFactory` backed by Java 21 `java.net.http.HttpClient` (`connectTimeout` on `HttpClient.Builder`, `readTimeout` on `JdkClientHttpRequestFactory`).
3. **URL scheme:** Reject `http://github.com/...`. Only `https://github.com/...` is accepted.
4. **Linked GitHub account `displayName`:** Always equals the canonical GitHub `login`.
5. **Author-discovery `default_branch`:** Always resolved server-side via `GET /repos/{owner}/{repo}`. No `branch` query parameter.
6. **Retry wait cap & retryable `5xx` statuses:** Maximum individual retry wait is **5 seconds** (`5_000ms`); longer server-requested waits fail fast with `429` (`GITHUB_RATE_LIMITED`). Retry **`429`, `502`, `503`, `504`**, and rate-limit **`403`** within the overall `HttpProperties.analyzeTimeBudgetMs()` deadline; do **not** retry other unexpected `5xx` responses (e.g., `500`).
7. **Repository response DTOs:** Keep `RepositorySummaryResponse` and `RepositoryDetailsResponse` as **separate** Java `record`s.

> **Note on `GET /users/{username}/repos`:** GitHub's REST API lists public owned repositories via `type=owner` (without a `visibility` query parameter). Mandatory service-side filtering of `private: true` (and failing with `502` on `private: null`) guarantees private repositories are never returned even if an authenticated token has private-repo scope.
>
> **Known `java.net.http.HttpClient` limitation:** `HttpClient.connectTimeout` is fixed at client-build time (`Math.min(connectTimeoutMs, analyzeTimeBudgetMs)`), whereas `JdkClientHttpRequestFactory.setReadTimeout(...)` sets the per-request `HttpRequest.timeout(...)` on each attempt, capping the HTTP exchange duration to the remaining overall budget.
