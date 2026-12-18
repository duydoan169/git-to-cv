# Group 1 Specification: Backend Foundation and Shared Infrastructure

- **Phase:** Phase 1 (v1.0) — Group 1
- **Status:** Draft (pending review and approval)
- **Date:** 2026-12-19
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Prerequisites / Baseline:** Initial repository skeleton (`aa477f6`), Java 21 toolchain, Spring Boot 4.2.0, Gradle wrapper 9.9.4, MySQL (`git_to_cv_db`), `project_context.md`.

---

## 1. Objective

Establish the minimal, reusable Spring Boot backend foundation required before Groups 2–8 implement domain features:

1. Fail-fast environment variable and `application.yaml` configuration.
2. Typed, validated `@ConfigurationProperties` bindings for `app.*`.
3. MySQL datasource and Flyway migration wiring (without premature schema tables).
4. Shared `ErrorResponse` contract, base `ApiException`, and global `@RestControllerAdvice`.
5. Request validation error handling.
6. Configurable CORS and minimal OpenAPI metadata.
7. Reusable Testcontainers MySQL integration-testing infrastructure that keeps unit tests Docker-free.

### Explicit Non-Goals (Out of Scope)

- No database tables, JPA entities, repositories, or `V1__...sql` placeholder migrations (introduced incrementally in Groups 2–8).
- No GitHub API client, Gemini AI client, Tier 0/1 analysis, CV bullet generation, verifier, or rate-limiter implementation.
- No scan behavior implementation: Group 1 only binds existing `app.scan.*` properties; **Group 2** owns the 300-commit author-discovery scan and **Group 3** owns the 100-commit timeline scan.
- No Spring Boot Actuator dependency or custom health endpoint.
- No Redis, queues, async workers, or additional infrastructure/dependencies.
- No `AGENTS.md` creation and no `.gitignore` changes.
- No frontend changes.

---

## 2. Target Package Layout

All Group 1 classes live under `backend/src/main/java/org/example/backend/`:

```text
org.example.backend/
├── BackendApplication.java                 # Existing entrypoint (enable @ConfigurationPropertiesScan if used)
├── config/                                 # New package introduced in Group 1
│   ├── CorsConfig.java
│   ├── CorsProperties.java
│   ├── DiffProperties.java
│   ├── GeminiProperties.java
│   ├── GitHubProperties.java
│   ├── HttpProperties.java
│   ├── OpenApiConfig.java
│   ├── RateLimitProperties.java
│   └── ScanProperties.java
├── exception/                              # Existing package (.gitkeep)
│   ├── ApiException.java
│   └── GlobalExceptionHandler.java
└── model/dto/response/                     # Existing package (.gitkeep)
    └── ErrorResponse.java
```

Test files under `backend/src/test/`:

```text
backend/src/test/
├── java/org/example/backend/
│   ├── <AbstractIntegrationTest or TestcontainersConfig>.java  # Reusable MySQL Testcontainers setup (chosen during implementation)
│   └── BackendApplicationTests.java        # Updated to verify startup with MySQL + Flyway + empty migrations
└── resources/
    └── application-test.yaml               # Test profile config with safe dummy secrets
```

---

## 3. Functional Requirements

- **FR-1 (Fail-fast configuration):** The backend must refuse to start when required credentials/secrets (`MYSQL_USER`, `MYSQL_PASSWORD`, `GITHUB_TOKEN`, `GEMINI_API_KEY`) are missing **or** explicitly blank/whitespace, or when `app.*` values violate their validation constraints.
  - *Missing vs. blank:* Omitting defaults on `${MYSQL_USER}`, `${MYSQL_PASSWORD}`, `${GITHUB_TOKEN}`, and `${GEMINI_API_KEY}` causes placeholder resolution to fail when a variable is **missing**, but does not by itself reject an **explicitly empty or whitespace-only** value (e.g., `KEY=`).
  - `GITHUB_TOKEN` and `GEMINI_API_KEY` reject blank values via `@NotBlank` on `GitHubProperties.token` and `GeminiProperties.apiKey`.
  - `MYSQL_USER` and `MYSQL_PASSWORD` must also reject blank values cleanly (e.g., via a minimal fail-fast startup validator checking `DataSourceProperties` username/password are non-blank, without duplicating datasource configuration or adding extra complexity).
- **FR-2 (Configurable CORS):** Browser requests targeting `/api/**` from the configured `app.cors.frontend-origin` must be permitted for methods `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`, with headers `*` and `allowCredentials(false)`. Origins must not be hardcoded.
- **FR-3 (Consistent error responses):** Every handled exception—application (`ApiException`), validation, malformed/missing request, resource-not-found, or unexpected server error—must return a JSON `ErrorResponse` body with accurate HTTP status, UTC timestamp, request URI, and concise message.
- **FR-4 (Actionable validation errors):** Request-input validation failures (request body and input-parameter validation) must return HTTP `400 Bad Request` with a concise summary `message`, `code: "VALIDATION_ERROR"`, and individual entries in `fieldErrors`. Internal/return-value validation failures must return HTTP `500 Internal Server Error` with a safe generic message.
- **FR-5 (Safe error disclosure):** API error responses must never include stack traces, SQL statements/details, secrets, environment variable values, or internal file/class paths.
- **FR-6 (OpenAPI documentation):** Swagger UI at `/swagger-ui.html` and the OpenAPI JSON spec must expose metadata with title `Git-to-CV API`, version `1.0.0`, and a short description.
- **FR-7 (Incremental Flyway startup):** The application must start cleanly with Flyway enabled and `hibernate.ddl-auto: validate` even when `src/main/resources/db/migration/` contains no migration scripts.
- **FR-8 (Isolated testing):** Integration tests requiring MySQL must use a reusable Testcontainers MySQL setup with `@ServiceConnection` and dummy external API config. Unit tests must remain runnable without Docker.

---

## 4. Configuration Requirements

### 4.1 `backend/src/main/resources/application.yaml`

- Keep `application.yaml` (do not rename or introduce `application.properties`).
- Keep `spring.config.import: optional:file:../.env[.properties]` (backend is standardized to run with `backend/` as the working directory).
- Change `spring.datasource.username` from `${MYSQL_USER:}` to `${MYSQL_USER}` (no empty default).
- Retain the canonical database default `git_to_cv_db`:
  - `jdbc:mysql://${MYSQL_HOST:localhost}:${MYSQL_PORT:3306}/${MYSQL_DATABASE:git_to_cv_db}`
- Retain existing settings:
  - `spring.application.name: git-to-cv`
  - `spring.datasource.password: ${MYSQL_PASSWORD}` (no default)
  - `spring.jpa.open-in-view: false`
  - `spring.jpa.hibernate.ddl-auto: validate`
  - `spring.jpa.properties.hibernate.jdbc.time_zone: UTC`
  - `spring.flyway.enabled: true`
  - `spring.flyway.locations: classpath:db/migration`
  - `server.port: ${SERVER_PORT:8080}`
  - `springdoc.swagger-ui.path: /swagger-ui.html`
- Retain existing `app.*` keys: `cors`, `github`, `gemini`, `http`, `rate-limit`, `scan`, `diff`.

### 4.2 Environment Variables Reference

| Variable | Default in `application.yaml` | Required at Startup |
|---|---|---|
| `MYSQL_HOST` | `localhost` | No |
| `MYSQL_PORT` | `3306` | No |
| `MYSQL_DATABASE` | `git_to_cv_db` | No |
| `MYSQL_USER` | *(none — fail fast)* | Yes |
| `MYSQL_PASSWORD` | *(none — fail fast)* | Yes |
| `GITHUB_TOKEN` | *(none — fail fast)* | Yes |
| `GEMINI_API_KEY` | *(none — fail fast)* | Yes |
| `GEMINI_MODEL` | `gemini-flash-lite-latest` | No |
| `GEMINI_THINKING_LEVEL` | `low` | No |
| `GITHUB_CONNECT_TIMEOUT_MS` | `5000` | No |
| `GITHUB_READ_TIMEOUT_MS` | `10000` | No |
| `GEMINI_CONNECT_TIMEOUT_MS` | `5000` | No |
| `GEMINI_READ_TIMEOUT_MS` | `20000` | No |
| `HTTP_MAX_RETRIES` | `3` | No |
| `ANALYZE_TIME_BUDGET_MS` | `30000` | No |
| `AI_DAILY_LIMIT_PER_IP` | `15` | No |
| `RATE_LIMIT_TIMEZONE` | `Asia/Ho_Chi_Minh` | No |
| `TRUST_FORWARDED_HEADERS` | `false` | No |
| `TIMELINE_COMMIT_LIMIT` | `100` | No |
| `AUTHOR_DISCOVERY_COMMIT_LIMIT` | `300` | No |
| `DIFF_MAX_CHARS_PER_FILE` | `4000` | No |
| `DIFF_MAX_INPUT_TOKENS` | `12000` | No |
| `SERVER_PORT` | `8080` | No |
| `FRONTEND_ORIGIN` | `http://localhost:5173` | No |

### 4.3 `backend/src/test/resources/application-test.yaml`

- Activated via `@ActiveProfiles("test")` on integration tests.
- Must provide safe, non-secret dummy values for `app.github.token` and `app.gemini.api-key` (and any other required non-datasource properties) so tests do not require a local `.env` file.
- Datasource connection details are supplied dynamically by Testcontainers `@ServiceConnection` (do not hardcode local MySQL host/port/credentials for integration tests).
- Must keep `spring.flyway.enabled: true`, `spring.flyway.locations: classpath:db/migration`, and `spring.jpa.hibernate.ddl-auto: validate` so tests mirror production behavior.
- Disable external `.env` import dependency in tests if needed (note: `optional:file:../.env[.properties]` is already optional, so explicit dummy overrides in `application-test.yaml` must win or avoid loading unintended local secrets).

---

## 5. Technical Requirements

### 5.1 Typed `@ConfigurationProperties` (`org.example.backend.config`)

- Use `@ConfigurationProperties(prefix = ...)` with `@Validated` and Bean Validation constraints proportional to each setting's purpose.
- Register via `@ConfigurationPropertiesScan` on `BackendApplication` (or explicit `@EnableConfigurationProperties`).
- Avoid overvalidation of optional settings and avoid adding properties for unimplemented future features.
- `ScanProperties` only binds the existing `app.scan.*` configuration values (`timelineCommitLimit` and `authorDiscoveryCommitLimit`). It must not implement scanning behavior: **Group 2** owns the 300-commit author-discovery scan, and **Group 3** owns the 100-commit timeline scan.

| Class | Prefix | Fields & Proportional Validation |
|---|---|---|
| `CorsProperties` | `app.cors` | `frontendOrigin` (`@NotBlank`) |
| `GitHubProperties` | `app.github` | `baseUrl` (`@NotBlank`), `token` (`@NotBlank`), `connectTimeoutMs` (`@Min(1)`), `readTimeoutMs` (`@Min(1)`) |
| `GeminiProperties` | `app.gemini` | `baseUrl` (`@NotBlank`), `apiKey` (`@NotBlank`), `model` (`@NotBlank`), `thinkingLevel` *(optional `String`, unconstrained)*, `connectTimeoutMs` (`@Min(1)`), `readTimeoutMs` (`@Min(1)`) |
| `HttpProperties` | `app.http` | `maxRetries` (`@Min(0)`), `analyzeTimeBudgetMs` (`@Min(1)`) |
| `RateLimitProperties` | `app.rate-limit` | `dailyLimitPerIp` (`@Min(1)`), `timezone` (`@NotBlank`), `trustForwardedHeaders` (`boolean`) |
| `ScanProperties` | `app.scan` | `timelineCommitLimit` (`@Min(1)`), `authorDiscoveryCommitLimit` (`@Min(1)`) |
| `DiffProperties` | `app.diff` | `maxCharsPerFile` (`@Min(1)`), `maxInputTokens` (`@Min(1)`) |

### 5.2 CORS Configuration (`CorsConfig`)

- Implement `WebMvcConfigurer` in `org.example.backend.config.CorsConfig`, injecting `CorsProperties`.
- Configure `CorsRegistry`:
  - Path pattern: `/api/**`
  - Allowed origins: `corsProperties.frontendOrigin()` (support comma-separated values only if explicitly needed later; single origin matches current `.env.example` / `application.yaml`)
  - Allowed methods: `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`
  - Allowed headers: `*`
  - `allowCredentials(false)`

### 5.3 OpenAPI Configuration (`OpenApiConfig`)

- Expose an `OpenAPI` `@Bean` in `org.example.backend.config.OpenApiConfig`.
- `Info` metadata:
  - `title`: `"Git-to-CV API"`
  - `version`: `"1.0.0"`
  - `description`: Short, factual description (e.g., `"Backend API for turning public GitHub commit activity into evidence-linked CV bullets."`)
- Do not add Spring Boot Actuator.

### 5.4 Flyway & MySQL

- Retain `spring-boot-starter-flyway` and `org.flywaydb:flyway-mysql` in `backend/build.gradle`.
- Retain `backend/src/main/resources/db/migration/.gitkeep` with no SQL migration files in Group 1.
- Do not add `spring-boot-starter-data-jpa` schema auto-creation (`ddl-auto: update` or `create` is disallowed).

---

## 6. Error-Handling Behavior

### 6.1 `ErrorResponse` DTO (`org.example.backend.model.dto.response.ErrorResponse`)

Use Lombok `@Data`, `@Builder`, and `@JsonInclude(JsonInclude.Include.NON_NULL)`:

| Field | Type | Presence | Description |
|---|---|---|---|
| `timestamp` | `LocalDateTime` | Always | `LocalDateTime.now(ZoneOffset.UTC)` |
| `status` | `int` | Always | Numeric HTTP status code (e.g., `400`, `404`, `500`) |
| `error` | `String` | Always | HTTP status reason phrase (e.g., `"Bad Request"`) |
| `message` | `String` | Always | Concise, developer-friendly summary (never leaks internals) |
| `path` | `String` | Always | Request URI (`HttpServletRequest.getRequestURI()`) |
| `fieldErrors` | `Map<String, String>` | Optional (`NON_NULL`) | Map of field/parameter name → validation message |
| `code` | `String` | Optional (`NON_NULL`) | Stable machine-readable application error code |

### 6.2 Base `ApiException` (`org.example.backend.exception.ApiException`)

- Extends `RuntimeException`.
- Holds `private final HttpStatus status;` and `private final String code;`.
- Constructors accept `(HttpStatus status, String code, String message)` and `(HttpStatus status, String code, String message, Throwable cause)`.
- Later groups (Groups 2–8) subclass `ApiException` for domain-specific errors (e.g., rate limit exceeded, upstream GitHub/Gemini failures, resource not found).

### 6.3 `GlobalExceptionHandler` (`org.example.backend.exception.GlobalExceptionHandler`)

Annotated with `@RestControllerAdvice`. Verify exact Spring Boot 4.2.0 / Spring Framework 7 exception signatures during implementation.

| Exception | HTTP Status | `code` | Behavior / `message` | `fieldErrors` |
|---|---|---|---|---|
| `ApiException` | `ex.getStatus()` | `ex.getCode()` | `ex.getMessage()` (caller responsible for safe text) | Omitted |
| `MethodArgumentNotValidException` | `400 Bad Request` | `"VALIDATION_ERROR"` | Concise summary (e.g., `"Validation failed for N field(s)"`) | `fieldName → defaultMessage` |
| `HandlerMethodValidationException` | `400 Bad Request` (input) / `500 Internal Server Error` (return value) | `"VALIDATION_ERROR"` (input) / `"INTERNAL_ERROR"` (return value) | Distinguish input-parameter validation failures from return-value validation failures (`isForReturnValue()`). Return `400` with concise summary for client input; return `500` with `"An unexpected error occurred"` for return-value failures (log server-side only). | Input only: parameter/field name → message when available; omitted on `500` |
| `ConstraintViolationException` | `400 Bad Request` (client input) / `500 Internal Server Error` (internal/persistence) | `"VALIDATION_ERROR"` (client input) / `"INTERNAL_ERROR"` (internal/persistence) | Map to `400` **only** when the violation represents invalid client input (e.g., parameter-level constraint violations on a controller method). Treat internal application or persistence-layer constraint violations as `500` with `"An unexpected error occurred"` (log server-side only). | Client input only: leaf property name → violation message; omitted on `500` |
| `HttpMessageNotReadableException` | `400 Bad Request` | `"MALFORMED_REQUEST"` | `"Malformed or unreadable request body"` (no parser stack/type details) | Omitted |
| `MethodArgumentTypeMismatchException` | `400 Bad Request` | `"INVALID_PARAMETER"` | `"Invalid value for parameter '<name>'"` | Omitted |
| `MissingServletRequestParameterException` | `400 Bad Request` | `"MISSING_PARAMETER"` | `"Required parameter '<name>' is missing"` | Omitted |
| `NoResourceFoundException` | `404 Not Found` | `"NOT_FOUND"` | `"Resource not found"` | Omitted |
| `Exception` (fallback) | `500 Internal Server Error` | `"INTERNAL_ERROR"` | `"An unexpected error occurred"` (log full exception server-side only) | Omitted |

---

## 7. Testing Requirements

### 7.1 Shared Testcontainers Infrastructure

- Create reusable MySQL integration-test infrastructure using `MySQLContainer` and Spring Boot `@ServiceConnection`.
- Keep the choice between an abstract integration-test base class and a reusable `@TestConfiguration` flexible; choose whichever works best with Spring Boot 4.2.0 and the existing project structure during implementation.
- Use `@ActiveProfiles("test")` so `application-test.yaml` supplies safe dummy values for external API configuration.
- Prefer a shared singleton container lifecycle (or reusable Spring Boot `@ServiceConnection` `@TestConfiguration` bean) to avoid restarting MySQL unnecessarily across integration test classes.
- Only tests that genuinely require MySQL / full Spring context should use this infrastructure; unit tests must **not** depend on Docker.

### 7.2 Required Verification Tests (to be designed in the next phase)

1. **Integration — Context startup (`BackendApplicationTests#contextLoads()`):**
   - Runs with `@ActiveProfiles("test")` and Testcontainers MySQL (`@ServiceConnection`).
   - Verifies Flyway executes cleanly against an empty `db/migration/` directory and Hibernate `ddl-auto: validate` passes.
   - Verifies `OpenAPI`, `CorsConfig`, `GlobalExceptionHandler`, and all `@ConfigurationProperties` beans load without error.
2. **Unit (Docker-free) — `GlobalExceptionHandler` / `ErrorResponse`:**
   - Using `MockMvc` standalone setup (or `@WebMvcTest` without DB) to verify each exception mapping returns the expected HTTP status, `code`, `message`, `path`, UTC `timestamp`, `fieldErrors` (where applicable), null-omission (`NON_NULL`), and no stack-trace/internal leakage.
   - Verify `HandlerMethodValidationException` distinguishes input-parameter (`400`) vs. return-value (`500`) failures.
   - Verify `ConstraintViolationException` maps client-input violations to `400` and internal/persistence violations to `500`.
3. **Unit (Docker-free) — Configuration & credential validation:**
   - Verify valid defaults bind cleanly to all `@ConfigurationProperties` classes.
   - Verify explicitly blank/whitespace values for `app.github.token` and `app.gemini.api-key` fail `@NotBlank` validation, and invalid numeric limits/timeouts/negative `maxRetries` fail validation.
   - Verify missing placeholders fail resolution and blank `MYSQL_USER` / `MYSQL_PASSWORD` values are rejected by the chosen datasource credential check (matching the actual implementation mechanism).
4. **Unit (Docker-free) — `CorsConfig`:**
   - Verify preflight / request CORS headers for `/api/**` allow `app.cors.frontend-origin`, configured methods/headers, and `allowCredentials=false`.
   - Verify an unconfigured origin does **not** receive an `Access-Control-Allow-Origin` permission header (noting that CORS is browser-enforced and does not itself reject requests at the server or act as authorization).

---

## 8. Acceptance Criteria

- [ ] `backend/src/main/resources/application.yaml` keeps `optional:file:../.env[.properties]`, uses `git_to_cv_db`, and sets `spring.datasource.username: ${MYSQL_USER}` (no empty default).
- [ ] Missing `MYSQL_USER`, `MYSQL_PASSWORD`, `GITHUB_TOKEN`, or `GEMINI_API_KEY` fails placeholder resolution at startup, and explicitly blank/whitespace values are rejected (`@NotBlank` for GitHub/Gemini credentials; minimal fail-fast check for datasource credentials).
- [ ] All 7 `@ConfigurationProperties` classes under `org.example.backend.config` bind their respective `app.*` prefixes with `@Validated` and proportional constraints, without implementing Group 2 (300-commit author discovery) or Group 3 (100-commit timeline) scan behavior.
- [ ] `CorsConfig` configures `/api/**` using `app.cors.frontend-origin`, methods `GET, POST, PUT, PATCH, DELETE, OPTIONS`, headers `*`, and `allowCredentials(false)`.
- [ ] `OpenApiConfig` exposes `OpenAPI` metadata (`Git-to-CV API`, `1.0.0`, short description); no Actuator dependency is added.
- [ ] `ErrorResponse`, `ApiException`, and `GlobalExceptionHandler` cover every exception listed in Section 6.3 (distinguishing client-input vs. return-value/internal validation failures), emit `LocalDateTime.now(ZoneOffset.UTC)`, omit null optional fields, and never leak stack traces/SQL/secrets/internal paths.
- [ ] `backend/src/main/resources/db/migration/` contains no placeholder SQL tables or future-group schemas.
- [ ] Reusable Testcontainers MySQL (`@ServiceConnection`) infrastructure and `backend/src/test/resources/application-test.yaml` exist with safe dummy external API values.
- [ ] Unit tests run and pass without Docker.
- [ ] `BackendApplicationTests#contextLoads()` passes against Testcontainers MySQL with Flyway enabled and an empty migration directory (`ddl-auto: validate`).
- [ ] No new unnecessary dependencies are added to `backend/build.gradle`.
- [ ] `frontend/` remains completely untouched.

---

## 9. Unresolved Details / Implementation-Time Verifications

These are minor technical verifications to confirm during implementation (not architectural blockers):

1. **Testcontainers 2.x / Spring Boot 4.2.0 coordinates and imports:** Confirm that `org.testcontainers:mysql` (unversioned in `build.gradle`) and `org.testcontainers:testcontainers-junit-jupiter` resolve cleanly with Spring Boot 4.2.0, and verify the exact `MySQLContainer` package import (`org.testcontainers.mysql.MySQLContainer` vs `org.testcontainers.containers.MySQLContainer`).
2. **Spring Framework 7 exception APIs:** Verify exact method signatures on `HandlerMethodValidationException` (e.g., `getParameterValidationResults()` / `getBeanResults()`) and `NoResourceFoundException` when writing `GlobalExceptionHandler`.
3. **Java `record` vs Lombok class for `@ConfigurationProperties`:** The spec defines typed classes without mandating records vs Lombok POJOs; pick whichever works most cleanly with Spring Boot 4.2.0 `@Validated` constructor binding and test assertions.
4. **Datasource blank-credential check:** Confirm the cleanest minimal startup check (e.g., validating `DataSourceProperties` username/password are non-blank when the application starts) so explicitly empty `MYSQL_USER=` / `MYSQL_PASSWORD=` values fail fast without duplicating datasource config.
5. **Testcontainers structure:** Choose between an abstract integration-test base class and a reusable `@TestConfiguration` based on what fits Spring Boot 4.2.0 cleanly during implementation.
6. **Repository note (outside Group 1 scope):** `project_context.md` remains untracked in Git due to the `project-context.md` hyphen entry in `.gitignore`; left untouched per instructions.
