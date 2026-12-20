# Group 1 Implementation Plan: Backend Foundation and Shared Infrastructure

- **Phase:** Phase 1 (v1.0) — Group 1
- **Specification:** `docs/specs/group-1-backend-foundation.md`
- **Date:** 2026-12-19
- **Scope:** Backend only (`backend/`). Frontend (`frontend/`) is out of scope and must not be modified.
- **Stack Baseline:** Java 21, Spring Boot 4.2.0, Spring Framework 7, Gradle wrapper 9.9.4, MySQL (`git_to_cv_db`), Testcontainers, SpringDoc 3.2.0.

---

## 1. Execution Rules & Boundaries

- Run all Gradle commands from `backend/` (`.\gradlew.bat ...` on Windows PowerShell).
- Do not add dependencies to `backend/build.gradle` (no Actuator, no Redis, no extra libraries).
- Do not create Flyway SQL migration files (`src/main/resources/db/migration/` stays `.gitkeep` only).
- Do not implement Group 2 (300-commit author discovery) or Group 3 (100-commit timeline scan) behavior.
- Do not put class-level `@Validated` on `@RestController` classes so controller validation flows through Spring Framework 7's `HandlerMethodValidationException`.
- Do not modify `frontend/`, `.gitignore`, `project_context.md`, or the approved specification.
- Do not read or commit `.env`.

---

## 2. Task Dependency Overview

```text
Task 1 (Build & Compatibility Check)
   ├──▶ Task 2 (application.yaml & @ConfigurationProperties + Credential Check)
   │       ├──▶ Task 3 (CorsConfig)
   │       └──▶ Task 4 (OpenApiConfig)
   ├──▶ Task 5 (ErrorResponse, ApiException, GlobalExceptionHandler)   [independent of Tasks 2–4]
   └──▶ Task 6 (Testcontainers MySQL Setup & application-test.yaml)    [depends on Task 1 + Task 2]
           └──▶ Task 7 (BackendApplicationTests#contextLoads)          [depends on Tasks 2–6]
                   └──▶ Task 8 (Full Verification Run)
```

Tasks **3**, **4**, and **5** are independent of each other once Tasks 1–2 are in place; Task **5** can even be implemented in parallel with Tasks 2–4.

---

## 3. Ordered Implementation Tasks

### Task 1: Baseline Build & Compatibility Check
- **Depends on:** None
- **Files modified:** None (read-only verification before writing code)
- **Actions:**
  1. Run `.\gradlew.bat -version` from `backend/` and confirm Java 21 / Gradle 9.9.4.
  2. Run `.\gradlew.bat compileJava compileTestJava --no-daemon` to verify dependency resolution for Spring Boot 4.2.0, `springdoc-openapi-starter-webmvc-ui:3.2.0`, and Testcontainers artifacts.
  3. Record actual API/package details for implementation *(completed in Task 1)*:
     - **Testcontainers 2.x (`2.0.5`):** `org.testcontainers:mysql` failed to resolve and was updated in `backend/build.gradle` to `org.testcontainers:testcontainers-mysql` (BOM-managed, no version pinned). Canonical import is non-generic `org.testcontainers.mysql.MySQLContainer`.
     - **Jackson 3 (`3.1.8`):** `ObjectMapper` is `tools.jackson.databind.ObjectMapper`; annotations remain in `com.fasterxml.jackson.annotation.*` (`jackson-annotations:2.21`).
     - **Spring Framework 7 (`7.1.0`):** `HandlerMethodValidationException` exposes `isForReturnValue()`, `getParameterValidationResults()`, `getCrossParameterValidationResults()`, and `visitResults(Visitor)` (no `getBeanResults()`). `NoResourceFoundException` uses a 3-arg constructor `(HttpMethod, String, String)`.
     - **Spring Boot `4.2.0` relocations:** `org.springframework.boot.jdbc.autoconfigure.DataSourceProperties` and `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`.
     - **SpringDoc `3.2.0`:** `SpringDocConfiguration`, `SpringDocWebMvcConfiguration`, and `SwaggerConfig` (exact `@WebMvcTest` imports confirmed in Task 4).
- **Expected result:** `compileJava` and `compileTestJava` succeed with zero dependency errors, and the exact imports for Tasks 2–7 are confirmed.
- **Note:** Only adjust `backend/build.gradle` if an existing declared coordinate fails to resolve in Spring Boot 4.2.0; stop and confirm before changing dependencies.

---

### Task 2: Configuration & Validated `@ConfigurationProperties` *(Completed)*
- **Depends on:** Task 1
- **Implementation notes:** Implemented the 7 `@Validated` Java `record` `@ConfigurationProperties` classes, `@ConfigurationPropertiesScan` on `BackendApplication`, the multi-document `on-profile: "!test"` guard in `application.yaml`, and `DataSourceCredentialsValidator` validating `ObjectProvider<JdbcConnectionDetails>`. `ConfigurationPropertiesValidationTest` removes `application-test.yaml` inside `missingRequiredEnvPlaceholdersFailResolution` so dummy test values do not mask missing placeholders in `application.yaml`.
- **Files to modify:**
  - `backend/src/main/resources/application.yaml`
  - `backend/src/main/java/org/example/backend/BackendApplication.java`
- **Files to create:**
  - `backend/src/main/java/org/example/backend/config/CorsProperties.java`
  - `backend/src/main/java/org/example/backend/config/GitHubProperties.java`
  - `backend/src/main/java/org/example/backend/config/GeminiProperties.java`
  - `backend/src/main/java/org/example/backend/config/HttpProperties.java`
  - `backend/src/main/java/org/example/backend/config/RateLimitProperties.java`
  - `backend/src/main/java/org/example/backend/config/ScanProperties.java`
  - `backend/src/main/java/org/example/backend/config/DiffProperties.java`
  - `backend/src/main/java/org/example/backend/config/DataSourceCredentialsValidator.java` *(minimal startup check rejecting blank/whitespace `MYSQL_USER` and `MYSQL_PASSWORD`)*
  - `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java`
- **Actions:**
  1. In `application.yaml`, change `spring.datasource.username` from `${MYSQL_USER:}` to `${MYSQL_USER}` (remove empty default). Keep `git_to_cv_db`, JPA (`open-in-view: false`, `ddl-auto: validate`, `time_zone: UTC`), Flyway, and all `app.*` keys unchanged.
  2. Guard `spring.config.import: optional:file:../.env[.properties]` in its own multi-document YAML section using `spring.config.activate.on-profile: "!test"` (see Section 4 note below). This preserves normal local startup from `backend/` while ensuring Spring Boot's `ConfigDataEnvironment` skips importing `../.env` whenever the `test` profile is active.
  3. Create the 7 typed `@ConfigurationProperties` classes with `@Validated` and proportional Jakarta Bean Validation constraints per spec Section 5.1 (prefer Java `record` if Spring Boot 4.2.0 constructor binding + `@Validated` behaves cleanly; otherwise Lombok POJO):
     - `CorsProperties` (`app.cors`): `frontendOrigin` (`@NotBlank`)
     - `GitHubProperties` (`app.github`): `baseUrl` (`@NotBlank`), `token` (`@NotBlank`), `connectTimeoutMs` (`@Min(1)`), `readTimeoutMs` (`@Min(1)`)
     - `GeminiProperties` (`app.gemini`): `baseUrl` (`@NotBlank`), `apiKey` (`@NotBlank`), `model` (`@NotBlank`), `thinkingLevel` (optional `String`, unconstrained), `connectTimeoutMs` (`@Min(1)`), `readTimeoutMs` (`@Min(1)`)
     - `HttpProperties` (`app.http`): `maxRetries` (`@Min(0)`), `analyzeTimeBudgetMs` (`@Min(1)`)
     - `RateLimitProperties` (`app.rate-limit`): `dailyLimitPerIp` (`@Min(1)`), `timezone` (`@NotBlank`), `trustForwardedHeaders` (`boolean`)
     - `ScanProperties` (`app.scan`): `timelineCommitLimit` (`@Min(1)`), `authorDiscoveryCommitLimit` (`@Min(1)`) — binding only, no scan logic
     - `DiffProperties` (`app.diff`): `maxCharsPerFile` (`@Min(1)`), `maxInputTokens` (`@Min(1)`)
  4. Enable `@ConfigurationPropertiesScan` on `BackendApplication`.
  5. Add `DataSourceCredentialsValidator` (e.g., validating `DataSourceProperties#getUsername()` and `#getPassword()` are non-blank during startup, using `ApplicationRunner` or bean initialization—ensure it does not duplicate datasource creation or run during pure slice tests that lack `DataSourceProperties`).
- **Tests (Docker-free):** `ConfigurationPropertiesValidationTest` (using `ApplicationContextRunner` + `ValidationAutoConfiguration`):
  - `allPropertiesBindValidValues()` (including `maxRetries = 0` and optional `thinkingLevel` omitted/blank)
  - `corsPropertiesRejectBlankFrontendOrigin()`
  - `gitHubPropertiesRejectInvalidValues()`
  - `geminiPropertiesRejectInvalidValues()`
  - `httpPropertiesRejectInvalidValues()`
  - `rateLimitPropertiesRejectInvalidValues()`
  - `scanPropertiesRejectInvalidValues()`
  - `diffPropertiesRejectInvalidValues()`
  - `datasourceCredentialCheckRejectsBlankOrWhitespaceCredentials()`
  - `missingRequiredEnvPlaceholdersFailResolution()` — loads `classpath:application.yaml` with `spring.profiles.active=test` (and verifies no property source for `../.env` is loaded) so a real local `../.env` is **never** read.
  - `testProfileDoesNotImportDotEnv()` — asserts that `ConfigurableEnvironment.getPropertySources()` contains no source imported from `../.env` when the `test` profile is active.
- **Verify:** `.\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --no-daemon`

---

### Task 3: Configurable CORS *(Completed)*
- **Depends on:** Task 2 (`CorsProperties`)
- **Can run in parallel with:** Tasks 4, 5
- **Files created:**
  - `backend/src/main/java/org/example/backend/config/CorsConfig.java`
  - `backend/src/test/java/org/example/backend/config/CorsConfigTest.java`
- **Implementation notes:** Uses existing `CorsProperties` unchanged; tested with Boot `4.2.0` `@WebMvcTest` (`org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`) and a non-localhost origin (`https://app.example.com`).
- **Actions:**
  1. Implement `WebMvcConfigurer` in `CorsConfig`, injecting `CorsProperties`.
  2. In `addCorsMappings(CorsRegistry registry)`:
     - Path pattern: `/api/**`
     - Allowed origins: `corsProperties.frontendOrigin()`
     - Allowed methods: `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`
     - Allowed headers: `*`
     - `allowCredentials(false)`
- **Tests (Docker-free):** `CorsConfigTest` (using `MockMvc` with a non-localhost origin `https://app.example.com` and dummy `/api/ping` and `/other/ping` endpoints):
  - `preflightAllowsConfiguredOriginOnApiPath()`
  - `preflightOmitsAllowOriginForUnconfiguredOrigin()` (asserts `Access-Control-Allow-Origin` is absent; does not assert server-side 403/auth rejection)
  - `corsDoesNotApplyOutsideApiPrefix()`
- **Verify:** `.\gradlew.bat test --tests "*CorsConfigTest" --no-daemon`

---

### Task 4: Minimal OpenAPI Metadata & Endpoint Verification *(Completed)*
- **Depends on:** Task 1
- **Can run in parallel with:** Tasks 2, 3, 5
- **Files created:**
  - `backend/src/main/java/org/example/backend/config/OpenApiConfig.java`
  - `backend/src/test/java/org/example/backend/config/OpenApiConfigTest.java`
  - `backend/src/test/java/org/example/backend/config/OpenApiEndpointsTest.java`
- **Implementation notes:** Tested SpringDoc `3.2.0` under Boot `4.2.0` `@WebMvcTest` without DB/Docker by adding `@EnableConfigurationProperties(CorsProperties.class)` (because `CorsConfig` is scanned) and `@ImportAutoConfiguration` for `SpringDocConfiguration`, `SpringDocConfigProperties`, `SpringDocWebMvcConfiguration`, `SwaggerConfig`, `SwaggerUiConfigProperties`, and `SwaggerUiOAuthProperties`.
- **Actions:**
  1. Create `OpenApiConfig` exposing an `OpenAPI` `@Bean` with `Info`:
     - `title`: `"Git-to-CV API"`
     - `version`: `"1.0.0"`
     - `description`: `"Backend API for turning public GitHub commit activity into evidence-linked CV bullets."`
  2. Keep `springdoc.swagger-ui.path: /swagger-ui.html` in `application.yaml`. Do not add Actuator.
- **Tests (Docker-free, MySQL-free):**
  - `OpenApiConfigTest#openApiMetadataMatchesSpec()` — direct unit test of `OpenApiConfig` bean metadata.
  - `OpenApiEndpointsTest` (`@WebMvcTest` importing `OpenApiConfig` and required SpringDoc auto-config, no DB):
    - `apiDocsEndpointReturnsConfiguredMetadata()` — `GET /v3/api-docs` returns `200 OK` with `$.info.title == "Git-to-CV API"`, `$.info.version == "1.0.0"`, non-blank `$.info.description`.
    - `swaggerUiHtmlIsAccessibleOrRedirects()` — `GET /swagger-ui.html` returns `200 OK` or `3xx` redirect to Swagger UI (e.g., `/swagger-ui/index.html`).
- **Verify:** `.\gradlew.bat test --tests "*OpenApiConfigTest" --tests "*OpenApiEndpointsTest" --no-daemon`

---

### Task 5: `ErrorResponse`, `ApiException`, and `GlobalExceptionHandler` *(Completed)*
- **Depends on:** Task 1
- **Can run in parallel with:** Tasks 2, 3, 4
- **Files created:**
  - `backend/src/main/java/org/example/backend/model/dto/response/ErrorResponse.java`
  - `backend/src/main/java/org/example/backend/exception/ApiException.java`
  - `backend/src/main/java/org/example/backend/exception/GlobalExceptionHandler.java`
  - `backend/src/test/java/org/example/backend/model/dto/response/ErrorResponseSerializationTest.java`
  - `backend/src/test/java/org/example/backend/exception/GlobalExceptionHandlerTest.java`
- **Implementation notes:** Uses Jackson 3 (`tools.jackson.databind.ObjectMapper`, `JsonNode.asString()`) in `ErrorResponseSerializationTest`, `com.fasterxml.jackson.annotation.JsonInclude(NON_NULL)` on `ErrorResponse`, Spring Framework `7.1.0` `HandlerMethodValidationException` (`isForReturnValue()` + `getParameterValidationResults()`), deterministic `500` for `ConstraintViolationException`, and 3-arg `NoResourceFoundException(HttpMethod, String, String)` in unit tests.
- **Actions:**
  1. Create `ErrorResponse` with Lombok `@Data`, `@Builder`, `@JsonInclude(JsonInclude.Include.NON_NULL)`:
     - `timestamp` (`LocalDateTime`, populated with `LocalDateTime.now(ZoneOffset.UTC)`)
     - `status` (`int`)
     - `error` (`String`)
     - `message` (`String`)
     - `path` (`String`)
     - `fieldErrors` (`Map<String, String>`, optional)
     - `code` (`String`, optional)
  2. Create `ApiException extends RuntimeException` with `final HttpStatus status`, `final String code`, and constructors `(status, code, message)` and `(status, code, message, cause)`.
  3. Create `GlobalExceptionHandler` (`@RestControllerAdvice`) handling every exception per spec Section 6.3:
     - `ApiException` → `ex.getStatus()`, `ex.getCode()`, `ex.getMessage()`
     - `MethodArgumentNotValidException` → `400`, `"VALIDATION_ERROR"`, concise summary, `fieldErrors`
     - `HandlerMethodValidationException`:
       - `isForReturnValue() == false` → `400`, `"VALIDATION_ERROR"`, concise summary, `fieldErrors` where available
       - `isForReturnValue() == true` → `500`, `"INTERNAL_ERROR"`, `"An unexpected error occurred"`, no `fieldErrors`, log server-side
     - `ConstraintViolationException` → deterministic `500`, `"INTERNAL_ERROR"`, `"An unexpected error occurred"`, no `fieldErrors`, log server-side (per the convention of not annotating controllers with class-level `@Validated`)
     - `HttpMessageNotReadableException` → `400`, `"MALFORMED_REQUEST"`, `"Malformed or unreadable request body"`
     - `MethodArgumentTypeMismatchException` → `400`, `"INVALID_PARAMETER"`, `"Invalid value for parameter '<name>'"`
     - `MissingServletRequestParameterException` → `400`, `"MISSING_PARAMETER"`, `"Required parameter '<name>' is missing"`
     - `NoResourceFoundException` → `404`, `"NOT_FOUND"`, `"Resource not found"`
     - `Exception` (fallback) → `500`, `"INTERNAL_ERROR"`, `"An unexpected error occurred"`, log full exception server-side only
  4. Ensure no stack traces, SQL text, secrets, or internal class/file paths ever appear in any response body.
- **Tests (Docker-free):**
  - `ErrorResponseSerializationTest` (using Jackson `ObjectMapper` matching Task 1's verified Jackson version):
    - `omitsNullOptionalFields()`
    - `includesOptionalFieldsWhenPresent()`
    - `serializesUtcTimestampAccurately()`
  - `GlobalExceptionHandlerTest` (`MockMvcBuilders.standaloneSetup` with nested dummy controller — no class-level `@Validated` — plus direct invocation where standalone `MockMvc` does not emit the exception natively):
    - Covers all 10 approved test methods covering every exception mapping above.
- **Verify:** `.\gradlew.bat test --tests "*ErrorResponseSerializationTest" --tests "*GlobalExceptionHandlerTest" --no-daemon`

---

### Task 6: Shared Testcontainers MySQL Infrastructure & `application-test.yaml` *(Completed)*
- **Depends on:** Task 1, Task 2
- **Files created:**
  - `backend/src/test/resources/application-test.yaml`
  - `backend/src/test/java/org/example/backend/TestcontainersConfig.java`
- **Files modified:**
  - `backend/src/test/java/org/example/backend/BackendApplicationTests.java` *(updated here so Task 6 verifies startup with MySQL + Flyway directly)*
- **Implementation notes:** Uses `@TestConfiguration(proxyBeanMethods = false)` with `@Bean @ServiceConnection MySQLContainer` (`org.testcontainers.mysql.MySQLContainer`, non-generic, Testcontainers `2.0.5`, image `mysql:8.4`). `application-test.yaml` supplies safe dummy values for `app.github.token` and `app.gemini.api-key`, keeps Flyway enabled and `ddl-auto: validate`, and omits hardcoded datasource credentials; `.env` isolation comes from the `!test` guard in `application.yaml`.
- **Actions:**
  1. Create `application-test.yaml`:
     - Do **not** rely on clearing `spring.config.import` inside `application-test.yaml`; Spring Boot processes imports from `application.yaml` during Config Data loading before profile-specific overrides can undo them. Isolation is enforced by the `spring.config.activate.on-profile: "!test"` document guard in `application.yaml` (Task 2).
     - Provide safe, non-secret dummy values for `app.github.token` and `app.gemini.api-key` (and any other required non-datasource properties).
     - Do not hardcode datasource URL/username/password (`@ServiceConnection` supplies them dynamically).
     - Keep `spring.flyway.enabled: true`, `spring.flyway.locations: classpath:db/migration`, and `spring.jpa.hibernate.ddl-auto: validate`.
  2. Create the reusable Testcontainers MySQL helper using non-generic `org.testcontainers.mysql.MySQLContainer` (Testcontainers `2.0.5`) and `@ServiceConnection`, using a singleton/shared container lifecycle so future integration tests reuse the container without restarting MySQL per class.
  3. Confirm unit tests (Tasks 2–5) do not import or extend the Testcontainers helper.
- **Verify:** Compiles cleanly via `.\gradlew.bat compileTestJava --no-daemon`.

---

### Task 7: Integration Context-Startup Test *(Completed)*
- **Depends on:** Tasks 2–6
- **Implementation notes:** Completed alongside Task 6; `BackendApplicationTests#contextLoads()` passes against Testcontainers MySQL 8.4 with Flyway enabled, empty `db/migration/`, `ddl-auto: validate`, no `.env` property source, and all Group 1 beans present.
- **Files to modify:**
  - `backend/src/test/java/org/example/backend/BackendApplicationTests.java`
- **Actions:**
  1. Annotate `BackendApplicationTests` with `@SpringBootTest`, `@ActiveProfiles("test")`, and `@Import(TestcontainersConfig.class)` (or extend `AbstractIntegrationTest`).
  2. In `contextLoads()`, verify the context starts cleanly against Testcontainers MySQL with Flyway enabled, empty `db/migration/`, and `ddl-auto: validate`.
  3. Assert that `OpenAPI`, `CorsConfig`, `GlobalExceptionHandler`, and all 7 `@ConfigurationProperties` beans are present in the application context.
  4. Assert that `ConfigurableEnvironment.getPropertySources()` does **not** include any property source loaded from `../.env` (verifying test isolation even when a local `.env` exists).
- **Verify (requires local Docker):** `.\gradlew.bat test --tests "org.example.backend.BackendApplicationTests" --no-daemon`

---

### Task 8: Full Verification Run & Diff Review *(Completed)*
- **Depends on:** Tasks 2–7
- **Implementation notes:** Full `.\gradlew.bat test --no-daemon` passed (**52/52 tests**, 0 failures, 0 errors, 0 skipped) and Group 1 was committed as `94f637d`.
- **Files modified:** None
- **Verification commands (run from `backend/`):**
  1. Docker-free unit + web slice tests:
     ```powershell
     .\gradlew.bat test --tests "*ConfigurationPropertiesValidationTest" --tests "*CorsConfigTest" --tests "*OpenApiConfigTest" --tests "*OpenApiEndpointsTest" --tests "*ErrorResponseSerializationTest" --tests "*GlobalExceptionHandlerTest" --no-daemon
     ```
     *Expected:* All pass without requiring Docker or a running MySQL server.
  2. Full backend build & test suite (requires Docker):
     ```powershell
     .\gradlew.bat test --no-daemon
     ```
     *Expected:* All unit tests, web slice tests, and `BackendApplicationTests#contextLoads` pass.
  3. Repository boundary check (from repo root):
     ```powershell
     git status --short
     ```
     *Expected:* Only Group 1 backend files/tests and Group 1 docs changed. `frontend/`, `.gitignore`, `project_context.md`, and `backend/src/main/resources/db/migration/` (still `.gitkeep` only) remain untouched as required.

---

## 4. Compatibility Checks Summary

| Area | What to Verify in Task 1 / Implementation |
|---|---|
| **Testcontainers 2.x + Boot 4.2.0** | **Resolved in Task 1:** updated `org.testcontainers:mysql` → `org.testcontainers:testcontainers-mysql` (BOM-managed `2.0.5`); canonical import is non-generic `org.testcontainers.mysql.MySQLContainer`. |
| **Jackson 3 vs. Jackson 2** | **Verified in Task 1:** `tools.jackson.databind.ObjectMapper` (`3.1.8`); annotations in `com.fasterxml.jackson.annotation.*` (`2.21`). Verify `LocalDateTime` serialization format in `ErrorResponseSerializationTest`. |
| **SpringDoc 3.2.0 + `@WebMvcTest`** | Auto-configuration classes (`SpringDocConfiguration`, `SpringDocWebMvcConfiguration`, `SwaggerConfig`) required in `OpenApiEndpointsTest` so `/v3/api-docs` and `/swagger-ui.html` load without JPA/DataSource/Docker. |
| **Spring Framework 7 Validation APIs** | **Verified in Task 1 (`7.1.0`):** `HandlerMethodValidationException` (`isForReturnValue()`, `getParameterValidationResults()`, `getCrossParameterValidationResults()`, `visitResults(Visitor)`); 3-arg `NoResourceFoundException(HttpMethod, String, String)`. |
| **`DataSourceProperties` in Boot 4.2.0** | **Verified in Task 1:** `org.springframework.boot.jdbc.autoconfigure.DataSourceProperties`. Ensure slice tests without a datasource do not trigger `DataSourceCredentialsValidator`. |
| **Config Data `.env` import isolation** | Confirm multi-document `spring.config.activate.on-profile: "!test"` in `application.yaml` skips `../.env` when `@ActiveProfiles("test")` is active while still importing `../.env` during normal runs from `backend/`. |

---

## 5. Complete Expected File Change List (During Implementation)

### Modified
- `backend/src/main/resources/application.yaml`
- `backend/src/main/java/org/example/backend/BackendApplication.java`
- `backend/src/test/java/org/example/backend/BackendApplicationTests.java`

### Created — Production
- `backend/src/main/java/org/example/backend/config/CorsProperties.java`
- `backend/src/main/java/org/example/backend/config/GitHubProperties.java`
- `backend/src/main/java/org/example/backend/config/GeminiProperties.java`
- `backend/src/main/java/org/example/backend/config/HttpProperties.java`
- `backend/src/main/java/org/example/backend/config/RateLimitProperties.java`
- `backend/src/main/java/org/example/backend/config/ScanProperties.java`
- `backend/src/main/java/org/example/backend/config/DiffProperties.java`
- `backend/src/main/java/org/example/backend/config/DataSourceCredentialsValidator.java`
- `backend/src/main/java/org/example/backend/config/CorsConfig.java`
- `backend/src/main/java/org/example/backend/config/OpenApiConfig.java`
- `backend/src/main/java/org/example/backend/model/dto/response/ErrorResponse.java`
- `backend/src/main/java/org/example/backend/exception/ApiException.java`
- `backend/src/main/java/org/example/backend/exception/GlobalExceptionHandler.java`

### Created — Tests
- `backend/src/test/resources/application-test.yaml`
- `backend/src/test/java/org/example/backend/TestcontainersConfig.java` *(or `AbstractIntegrationTest.java`)*
- `backend/src/test/java/org/example/backend/config/ConfigurationPropertiesValidationTest.java`
- `backend/src/test/java/org/example/backend/config/CorsConfigTest.java`
- `backend/src/test/java/org/example/backend/config/OpenApiConfigTest.java`
- `backend/src/test/java/org/example/backend/config/OpenApiEndpointsTest.java`
- `backend/src/test/java/org/example/backend/model/dto/response/ErrorResponseSerializationTest.java`
- `backend/src/test/java/org/example/backend/exception/GlobalExceptionHandlerTest.java`
