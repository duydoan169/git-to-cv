package org.example.backend.service.impl;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongConsumer;
import org.example.backend.config.GitHubProperties;
import org.example.backend.config.HttpProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.service.GitHubClient;
import org.example.backend.util.GitHubLinkHeaderParser;
import org.example.backend.util.GitHubUrlParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.UnknownContentTypeException;
import org.springframework.web.util.UriBuilder;

@Service
public class RestClientGitHubClient implements GitHubClient {

	public static final String GITHUB_EMPTY_REPOSITORY = "GITHUB_EMPTY_REPOSITORY";

	private static final Logger log = LoggerFactory.getLogger(RestClientGitHubClient.class);
	private static final String INVALID_RESPONSE_MESSAGE = "GitHub API returned an invalid response";
	private static final String UPSTREAM_UNAVAILABLE_MESSAGE = "GitHub API is temporarily unavailable";
	private static final String HEADER_RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
	private static final String HEADER_RATE_LIMIT_RESET = "X-RateLimit-Reset";
	private static final long BASE_BACKOFF_MS = 250L;
	private static final long MAX_RETRY_WAIT_MS = 5_000L;

	private static final ParameterizedTypeReference<List<GitHubRepository>> REPO_LIST_TYPE =
			new ParameterizedTypeReference<>() {
			};
	private static final ParameterizedTypeReference<GitHubRepository> REPO_TYPE =
			new ParameterizedTypeReference<>() {
			};
	private static final ParameterizedTypeReference<List<GitHubCommit>> COMMIT_LIST_TYPE =
			new ParameterizedTypeReference<>() {
			};
	private static final ParameterizedTypeReference<GitHubCommitDetailResponse> COMMIT_DETAIL_TYPE =
			new ParameterizedTypeReference<>() {
			};

	private final GitHubProperties gitHubProperties;
	private final HttpProperties httpProperties;
	private final Function<Duration, RestClient> restClientProvider;
	private final Clock clock;
	private final LongConsumer sleeper;

	@Autowired
	public RestClientGitHubClient(
			GitHubProperties gitHubProperties,
			HttpProperties httpProperties,
			@Qualifier("githubRestClientProvider") Function<Duration, RestClient> restClientProvider
	) {
		this(gitHubProperties, httpProperties, restClientProvider, Clock.systemUTC(), RestClientGitHubClient::sleepMillis);
	}

	RestClientGitHubClient(
			GitHubProperties gitHubProperties,
			HttpProperties httpProperties,
			Function<Duration, RestClient> restClientProvider,
			Clock clock,
			LongConsumer sleeper
	) {
		this.gitHubProperties = gitHubProperties;
		this.httpProperties = httpProperties;
		this.restClientProvider = restClientProvider;
		this.clock = clock;
		this.sleeper = sleeper;
	}

	@Override
	public GitHubResponse<List<GitHubRepository>> listUserRepositories(
			String username,
			int page,
			int perPage,
			String ifNoneMatch
	) {
		return executeGet(
				uriBuilder -> uriBuilder.path("/users/{username}/repos")
						.queryParam("type", "owner")
						.queryParam("sort", "updated")
						.queryParam("direction", "desc")
						.queryParam("per_page", perPage)
						.queryParam("page", page)
						.build(username),
				REPO_LIST_TYPE,
				ifNoneMatch,
				false
		);
	}

	@Override
	public GitHubResponse<GitHubRepository> getRepository(String owner, String repo, String ifNoneMatch) {
		return executeGet(
				uriBuilder -> uriBuilder.path("/repos/{owner}/{repo}").build(owner, repo),
				REPO_TYPE,
				ifNoneMatch,
				false
		);
	}

	@Override
	public GitHubResponse<List<GitHubCommit>> listCommits(
			String owner,
			String repo,
			String branch,
			String author,
			int page,
			int perPage,
			String ifNoneMatch
	) {
		return executeGet(
				uriBuilder -> {
					uriBuilder.path("/repos/{owner}/{repo}/commits")
							.queryParam("sha", branch);
					if (author != null && !author.isBlank()) {
						uriBuilder.queryParam("author", author);
					}
					return uriBuilder.queryParam("per_page", perPage)
							.queryParam("page", page)
							.build(owner, repo);
				},
				COMMIT_LIST_TYPE,
				ifNoneMatch,
				true
		);
	}

	@Override
	public GitHubResponse<GitHubCommitDetailResponse> getCommit(
			String owner,
			String repo,
			String sha,
			String ifNoneMatch
	) {
		return executeGet(
				uriBuilder -> uriBuilder.path("/repos/{owner}/{repo}/commits/{sha}").build(owner, repo, sha),
				COMMIT_DETAIL_TYPE,
				ifNoneMatch,
				false
		);
	}

	private <T> GitHubResponse<T> executeGet(
			Function<UriBuilder, URI> uriFunction,
			ParameterizedTypeReference<T> bodyType,
			String ifNoneMatch,
			boolean emptyRepoOnConflict
	) {
		Instant deadline = clock.instant().plusMillis(httpProperties.analyzeTimeBudgetMs());
		int maxRetries = httpProperties.maxRetries();

		for (int attempt = 1; ; attempt++) {
			long remainingBudgetMs = Duration.between(clock.instant(), deadline).toMillis();
			if (remainingBudgetMs <= 0) {
				throw GitHubApiException.timeout();
			}

			Duration effectiveTimeout = Duration.ofMillis(Math.min(gitHubProperties.readTimeoutMs(), remainingBudgetMs));
			RestClient client = restClientProvider.apply(effectiveTimeout);

			RestClient.RequestHeadersSpec<?> requestSpec = client.get().uri(uriFunction);
			if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
				requestSpec = requestSpec.header(HttpHeaders.IF_NONE_MATCH, ifNoneMatch);
			}

			AttemptResult<T> result;
			try {
				result = requestSpec.exchange((request, response) -> {
					validateRequestOrigin(request.getURI());
					return handleExchange(response, bodyType, ifNoneMatch, emptyRepoOnConflict);
				});
			} catch (GitHubApiException ex) {
				throw ex;
			} catch (ResourceAccessException ex) {
				throw GitHubApiException.timeout(ex);
			} catch (HttpMessageConversionException | UnknownContentTypeException ex) {
				log.warn("GitHub API response conversion failed: {}", ex.getClass().getSimpleName());
				throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE, ex);
			} catch (RestClientException ex) {
				if (isConversionCause(ex)) {
					log.warn("GitHub API response deserialization failed: {}", ex.getClass().getSimpleName());
					throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE, ex);
				}
				log.warn("GitHub API client request failed: {}", ex.getClass().getSimpleName());
				throw GitHubApiException.upstreamError(UPSTREAM_UNAVAILABLE_MESSAGE, ex);
			}

			if (result.response() != null) {
				return result.response();
			}

			RetryDecision retry = result.retryDecision();
			if (retry.serverRequestedWaitMs() != null && retry.serverRequestedWaitMs() > MAX_RETRY_WAIT_MS) {
				throw GitHubApiException.rateLimited();
			}

			long remainingAfterAttemptMs = Duration.between(clock.instant(), deadline).toMillis();
			if (remainingAfterAttemptMs <= 0) {
				throw GitHubApiException.timeout();
			}

			if (attempt > maxRetries) {
				throw retry.rateLimited()
						? GitHubApiException.rateLimited()
						: GitHubApiException.upstreamError(UPSTREAM_UNAVAILABLE_MESSAGE);
			}

			long waitMs = retry.serverRequestedWaitMs() != null
					? retry.serverRequestedWaitMs()
					: Math.min(MAX_RETRY_WAIT_MS, BASE_BACKOFF_MS * (1L << Math.min(attempt - 1, 20)));

			if (waitMs > remainingAfterAttemptMs) {
				throw GitHubApiException.timeout();
			}

			if (waitMs > 0) {
				sleeper.accept(waitMs);
			}
		}
	}

	private <T> AttemptResult<T> handleExchange(
			RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response,
			ParameterizedTypeReference<T> bodyType,
			String ifNoneMatch,
			boolean emptyRepoOnConflict
	) throws java.io.IOException {
		HttpStatusCode statusCode = response.getStatusCode();
		int rawStatus = statusCode.value();
		HttpHeaders headers = response.getHeaders();

		// 1. Handle 304 Not Modified before body conversion.
		if (rawStatus == HttpStatus.NOT_MODIFIED.value()) {
			String etag = headers.getETag();
			return AttemptResult.done(new GitHubResponse<>(null, etag != null ? etag : ifNoneMatch, true, null));
		}

		// 2. Handle 409 Conflict on commit-listing BEFORE generic 4xx mapping.
		if (emptyRepoOnConflict && rawStatus == HttpStatus.CONFLICT.value()) {
			throw new GitHubApiException(
					HttpStatus.CONFLICT,
					GITHUB_EMPTY_REPOSITORY,
					"GitHub repository is empty"
			);
		}

		// 3. Handle retryable HTTP statuses: 429, 502, 503, 504, and rate-limit 403.
		boolean isRateLimit403 = rawStatus == HttpStatus.FORBIDDEN.value() && isRateLimitResponse(headers);
		if (rawStatus == HttpStatus.TOO_MANY_REQUESTS.value() || isRateLimit403) {
			Long serverWaitMs = parseServerRetryWaitMs(headers, isRateLimit403);
			return AttemptResult.retry(new RetryDecision(true, serverWaitMs));
		}
		if (rawStatus == HttpStatus.BAD_GATEWAY.value()
				|| rawStatus == HttpStatus.SERVICE_UNAVAILABLE.value()
				|| rawStatus == HttpStatus.GATEWAY_TIMEOUT.value()) {
			Long serverWaitMs = parseRetryAfterMs(headers.getFirst(HttpHeaders.RETRY_AFTER));
			return AttemptResult.retry(new RetryDecision(false, serverWaitMs));
		}

		// 4. Handle non-retryable HTTP status codes.
		if (rawStatus == HttpStatus.UNAUTHORIZED.value()) {
			throw GitHubApiException.authError();
		}
		if (rawStatus == HttpStatus.FORBIDDEN.value()) {
			throw GitHubApiException.accessForbidden();
		}
		if (rawStatus == HttpStatus.NOT_FOUND.value()) {
			throw GitHubApiException.resourceNotFound();
		}
		if (statusCode.is4xxClientError()) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
		if (statusCode.is5xxServerError()) {
			throw GitHubApiException.upstreamError(UPSTREAM_UNAVAILABLE_MESSAGE);
		}

		// 5. Successful response: deserialize body, validate Link header origin, capture ETag.
		T body = response.bodyTo(bodyType);
		if (body == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		String nextPageUrl = GitHubLinkHeaderParser.extractNextUrl(headers.getFirst(HttpHeaders.LINK));
		if (nextPageUrl != null) {
			validateAllowedOrigin(nextPageUrl);
		}

		return AttemptResult.done(new GitHubResponse<>(body, headers.getETag(), false, nextPageUrl));
	}

	private void validateRequestOrigin(URI requestUri) {
		if (requestUri == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
		validateAllowedOrigin(requestUri.toString());
	}

	void validateAllowedOrigin(String candidateUrl) {
		if (candidateUrl == null || candidateUrl.isBlank()) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
		URI candidate;
		try {
			candidate = URI.create(candidateUrl.trim());
		} catch (IllegalArgumentException ex) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE, ex);
		}
		if (candidate.getRawUserInfo() != null
				|| !GitHubUrlParser.isSameOrigin(gitHubProperties.baseUrl(), candidateUrl)) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
	}

	private boolean isRateLimitResponse(HttpHeaders headers) {
		String remaining = headers.getFirst(HEADER_RATE_LIMIT_REMAINING);
		if (remaining != null && "0".equals(remaining.trim())) {
			return true;
		}
		String retryAfter = headers.getFirst(HttpHeaders.RETRY_AFTER);
		return retryAfter != null && !retryAfter.isBlank();
	}

	private Long parseServerRetryWaitMs(HttpHeaders headers, boolean allowRateLimitReset) {
		Long retryAfterMs = parseRetryAfterMs(headers.getFirst(HttpHeaders.RETRY_AFTER));
		if (retryAfterMs != null) {
			return retryAfterMs;
		}
		if (allowRateLimitReset) {
			return parseRateLimitResetMs(headers.getFirst(HEADER_RATE_LIMIT_RESET));
		}
		return null;
	}

	private Long parseRetryAfterMs(String retryAfter) {
		if (retryAfter == null || retryAfter.isBlank()) {
			return null;
		}
		String trimmed = retryAfter.trim();
		try {
			long seconds = Long.parseLong(trimmed);
			return Math.max(0L, seconds * 1_000L);
		} catch (NumberFormatException ignored) {
			// Fall through to HTTP-date parsing.
		}
		try {
			Instant target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
			return Math.max(0L, Duration.between(clock.instant(), target).toMillis());
		} catch (DateTimeParseException ignored) {
			return null;
		}
	}

	private Long parseRateLimitResetMs(String resetHeader) {
		if (resetHeader == null || resetHeader.isBlank()) {
			return null;
		}
		try {
			long resetEpochSeconds = Long.parseLong(resetHeader.trim());
			long nowEpochSeconds = clock.instant().getEpochSecond();
			return Math.max(0L, (resetEpochSeconds - nowEpochSeconds) * 1_000L);
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private static boolean isConversionCause(Throwable ex) {
		Throwable current = ex.getCause();
		while (current != null) {
			String className = current.getClass().getName();
			if (current instanceof HttpMessageConversionException
					|| className.startsWith("tools.jackson.")
					|| className.startsWith("com.fasterxml.jackson.")) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private static void sleepMillis(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw GitHubApiException.timeout(ex);
		}
	}

	private record RetryDecision(boolean rateLimited, Long serverRequestedWaitMs) {
	}

	private record AttemptResult<T>(GitHubResponse<T> response, RetryDecision retryDecision) {
		static <T> AttemptResult<T> done(GitHubResponse<T> response) {
			return new AttemptResult<>(response, null);
		}

		static <T> AttemptResult<T> retry(RetryDecision retryDecision) {
			return new AttemptResult<>(null, retryDecision);
		}
	}
}
