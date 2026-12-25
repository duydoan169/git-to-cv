package org.example.backend.service.impl;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.example.backend.config.GitHubClientConfig;
import org.example.backend.config.GitHubProperties;
import org.example.backend.config.HttpProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.service.GitHubClient.GitHubCommit;
import org.example.backend.service.GitHubClient.GitHubCommitDetailResponse;
import org.example.backend.service.GitHubClient.GitHubCommitFile;
import org.example.backend.service.GitHubClient.GitHubRepository;
import org.example.backend.service.GitHubClient.GitHubResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestClientGitHubClientTest {

	private static final String BASE_URL = "https://api.github.com";
	private static final String TEST_TOKEN = "dummy-secret-token-xyz";
	private static final Instant FIXED_NOW = Instant.parse("2026-12-25T00:00:00Z");

	private record TestHarness(
			RestClientGitHubClient client,
			MockRestServiceServer server,
			List<Duration> recordedTimeouts,
			List<Long> recordedSleeps,
			AtomicReference<Instant> currentInstant
	) {
	}

	private TestHarness createHarness(int maxRetries, int readTimeoutMs, int timeBudgetMs) {
		GitHubProperties gitHubProps = new GitHubProperties(BASE_URL, TEST_TOKEN, 5_000, readTimeoutMs);
		HttpProperties httpProps = new HttpProperties(maxRetries, timeBudgetMs);

		GitHubClientConfig config = new GitHubClientConfig();
		RestClient.Builder builder = config.githubRestClientBuilder(gitHubProps);
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		List<Duration> recordedTimeouts = new ArrayList<>();
		List<Long> recordedSleeps = new ArrayList<>();
		AtomicReference<Instant> currentInstant = new AtomicReference<>(FIXED_NOW);

		Clock clock = new Clock() {
			@Override
			public ZoneOffset getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(java.time.ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return currentInstant.get();
			}
		};

		Function<Duration, RestClient> provider = timeout -> {
			recordedTimeouts.add(timeout);
			return builder.clone().build();
		};

		RestClientGitHubClient client = new RestClientGitHubClient(
				gitHubProps,
				httpProps,
				provider,
				clock,
				millis -> {
					recordedSleeps.add(millis);
					currentInstant.updateAndGet(now -> now.plusMillis(millis));
				}
		);
		return new TestHarness(client, server, recordedTimeouts, recordedSleeps, currentInstant);
	}

	@Test
	void listUserRepositoriesSendsRequiredHeadersAndQueryParamsAndParsesLinkAndEtag() {
		TestHarness h = createHarness(2, 10_000, 30_000);
		String json = """
				[
				  {
				    "id": 1296269,
				    "name": "Hello-World",
				    "full_name": "octocat/Hello-World",
				    "owner": { "login": "octocat" },
				    "default_branch": "master",
				    "html_url": "https://github.com/octocat/Hello-World",
				    "description": "Demo repo",
				    "language": "Java",
				    "fork": false,
				    "archived": true,
				    "private": false,
				    "updated_at": "2026-12-20T08:15:30Z"
				  }
				]
				""";
		HttpHeaders headers = new HttpHeaders();
		headers.setETag("\"etag-repos-1\"");
		headers.add(HttpHeaders.LINK,
				"<https://api.github.com/users/octocat/repos?type=owner&sort=updated&direction=desc&per_page=30&page=2>; rel=\"next\"");

		h.server().expect(requestTo(
						BASE_URL + "/users/octocat/repos?type=owner&sort=updated&direction=desc&per_page=30&page=1"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_TOKEN))
				.andExpect(header(HttpHeaders.ACCEPT, "application/vnd.github+json"))
				.andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
				.andExpect(header(HttpHeaders.USER_AGENT, "git-to-cv"))
				.andRespond(withSuccess(json, MediaType.APPLICATION_JSON).headers(headers));

		GitHubResponse<List<GitHubRepository>> response = h.client().listUserRepositories("octocat", 1, 30);

		assertThat(response.notModified()).isFalse();
		assertThat(response.etag()).isEqualTo("\"etag-repos-1\"");
		assertThat(response.nextPageUrl()).isEqualTo(
				"https://api.github.com/users/octocat/repos?type=owner&sort=updated&direction=desc&per_page=30&page=2");
		assertThat(response.body()).hasSize(1);
		GitHubRepository repo = response.body().getFirst();
		assertThat(repo.id()).isEqualTo(1296269L);
		assertThat(repo.fullName()).isEqualTo("octocat/Hello-World");
		assertThat(repo.defaultBranch()).isEqualTo("master");
		assertThat(repo.isPrivate()).isFalse();
		assertThat(repo.archived()).isTrue();
		h.server().verify();
	}

	@Test
	void deserializesPrivateFieldTrueFalseAndMissingAsNull() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/private-repo"))
				.andRespond(withSuccess("{\"id\":1,\"name\":\"private-repo\",\"fork\":false,\"archived\":false,\"private\":true}",
						MediaType.APPLICATION_JSON));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/public-repo"))
				.andRespond(withSuccess("{\"id\":2,\"name\":\"public-repo\",\"fork\":false,\"archived\":false,\"private\":false}",
						MediaType.APPLICATION_JSON));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/missing-repo"))
				.andRespond(withSuccess("{\"id\":3,\"name\":\"missing-repo\",\"fork\":false,\"archived\":false}",
						MediaType.APPLICATION_JSON));

		assertThat(h.client().getRepository("octocat", "private-repo").body().isPrivate()).isTrue();
		assertThat(h.client().getRepository("octocat", "public-repo").body().isPrivate()).isFalse();
		assertThat(h.client().getRepository("octocat", "missing-repo").body().isPrivate()).isNull();
		h.server().verify();
	}

	@Test
	void sendsIfNoneMatchAndHandlesNotModified304() {
		TestHarness h = createHarness(1, 10_000, 30_000);
		HttpHeaders responseHeaders = new HttpHeaders();
		responseHeaders.setETag("\"etag-v2\"");

		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andExpect(header(HttpHeaders.IF_NONE_MATCH, "\"etag-v1\""))
				.andRespond(withStatus(HttpStatus.NOT_MODIFIED).headers(responseHeaders));

		GitHubResponse<GitHubRepository> response =
				h.client().getRepository("octocat", "Hello-World", "\"etag-v1\"");

		assertThat(response.notModified()).isTrue();
		assertThat(response.body()).isNull();
		assertThat(response.etag()).isEqualTo("\"etag-v2\"");
		assertThat(response.nextPageUrl()).isNull();
		h.server().verify();
	}

	@Test
	void listCommitsUsesExpectedQueryParamsAndParsesCommitPayload() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		String json = """
				[
				  {
				    "sha": "abc123",
				    "author": { "login": "octocat" },
				    "commit": {
				      "message": "Add feature\\n\\nDetails",
				      "author": { "name": "Octo Cat", "email": "octo@example.com", "date": "2026-12-20T08:15:30Z" }
				    },
				    "parents": [{ "sha": "def456" }]
				  },
				  {
				    "sha": "def456",
				    "author": null,
				    "commit": {
				      "author": { "name": "Jane Doe" }
				    },
				    "parents": []
				  }
				]
				""";
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits?sha=develop&per_page=100&page=2"))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

		GitHubResponse<List<GitHubCommit>> response =
				h.client().listCommits("octocat", "Hello-World", "develop", 2, 100);

		assertThat(response.body()).hasSize(2);
		GitHubCommit first = response.body().getFirst();
		assertThat(first.sha()).isEqualTo("abc123");
		assertThat(first.author().login()).isEqualTo("octocat");
		assertThat(first.commit().message()).isEqualTo("Add feature\n\nDetails");
		assertThat(first.commit().author().date()).isEqualTo("2026-12-20T08:15:30Z");
		assertThat(first.parents()).hasSize(1);

		GitHubCommit second = response.body().get(1);
		assertThat(second.commit().message()).isNull();
		assertThat(second.commit().author().date()).isNull();
		h.server().verify();
	}

	@Test
	void listCommitsIncludesAuthorQueryParamOnlyWhenNonBlank() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		h.server().expect(requestTo(
						BASE_URL + "/repos/octocat/Hello-World/commits?sha=main&author=octocat&per_page=100&page=1"))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits?sha=main&per_page=100&page=1"))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits?sha=main&per_page=100&page=1"))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

		assertThat(h.client().listCommits("octocat", "Hello-World", "main", "octocat", 1, 100, null).body()).isEmpty();
		assertThat(h.client().listCommits("octocat", "Hello-World", "main", null, 1, 100, null).body()).isEmpty();
		assertThat(h.client().listCommits("octocat", "Hello-World", "main", "   ", 1, 100, null).body()).isEmpty();
		h.server().verify();
	}

	@Test
	void retriesOn429WithRetryAfterDeltaSecondsAndSucceeds() {
		TestHarness h = createHarness(2, 10_000, 30_000);
		HttpHeaders retryHeaders = new HttpHeaders();
		retryHeaders.add(HttpHeaders.RETRY_AFTER, "2");

		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(retryHeaders));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withSuccess("{\"id\":1,\"name\":\"Hello-World\",\"fork\":false,\"archived\":false,\"private\":false}",
						MediaType.APPLICATION_JSON));

		GitHubResponse<GitHubRepository> response = h.client().getRepository("octocat", "Hello-World");

		assertThat(response.body().id()).isEqualTo(1L);
		assertThat(h.recordedSleeps()).containsExactly(2_000L);
		h.server().verify();
	}

	@Test
	void retriesOnRateLimit403WithResetHeaderAndHttpDateRetryAfter() {
		TestHarness h = createHarness(2, 10_000, 30_000);

		HttpHeaders rateLimitHeaders = new HttpHeaders();
		rateLimitHeaders.add("X-RateLimit-Remaining", "0");
		rateLimitHeaders.add("X-RateLimit-Reset", String.valueOf(FIXED_NOW.getEpochSecond() + 1));

		String httpDate = DateTimeFormatter.RFC_1123_DATE_TIME
				.format(ZonedDateTime.ofInstant(FIXED_NOW.plusSeconds(3), ZoneOffset.UTC));
		HttpHeaders dateRetryHeaders = new HttpHeaders();
		dateRetryHeaders.add(HttpHeaders.RETRY_AFTER, httpDate);

		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.FORBIDDEN).headers(rateLimitHeaders));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(dateRetryHeaders));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withSuccess("{\"id\":1,\"name\":\"Hello-World\",\"fork\":false,\"archived\":false,\"private\":false}",
						MediaType.APPLICATION_JSON));

		GitHubResponse<GitHubRepository> response = h.client().getRepository("octocat", "Hello-World");

		assertThat(response.body().id()).isEqualTo(1L);
		assertThat(h.recordedSleeps()).containsExactly(1_000L, 2_000L);
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(ints = { 502, 503, 504 })
	void retriesTransient5xxWithExponentialBackoffAndMapsTo502WhenExhaustedWithTimeRemaining(int status) {
		TestHarness h = createHarness(2, 10_000, 30_000);
		for (int i = 0; i < 3; i++) {
			h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
					.andRespond(withStatus(HttpStatus.valueOf(status)));
		}

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		assertThat(h.recordedSleeps()).containsExactly(250L, 500L);
		h.server().verify();
	}

	@Test
	void retries429ExhaustedWithTimeRemainingReturns429() {
		TestHarness h = createHarness(1, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_RATE_LIMITED);
				});
		assertThat(h.recordedSleeps()).containsExactly(250L);
		h.server().verify();
	}

	@Test
	void serverRequestedWaitExceedingFiveSecondsFailsImmediatelyWith429() {
		TestHarness h = createHarness(3, 10_000, 30_000);
		HttpHeaders headers = new HttpHeaders();
		headers.add(HttpHeaders.RETRY_AFTER, "6");

		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_RATE_LIMITED);
				});
		assertThat(h.recordedSleeps()).isEmpty();
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(ints = { 429, 502, 503, 504 })
	void overallDeadlineExhaustionAlwaysReturns504RegardlessOfRetryableStatus(int status) {
		TestHarness h = createHarness(3, 10_000, 200);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.valueOf(status)));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_TIMEOUT);
				});
		assertThat(h.recordedTimeouts()).containsExactly(Duration.ofMillis(200));
		assertThat(h.recordedSleeps()).isEmpty();
		h.server().verify();
	}

	@Test
	void perAttemptTimeoutIsCappedToRemainingBudget() {
		TestHarness h = createHarness(2, 10_000, 600);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withSuccess("{\"id\":1,\"name\":\"Hello-World\",\"fork\":false,\"archived\":false,\"private\":false}",
						MediaType.APPLICATION_JSON));

		h.client().getRepository("octocat", "Hello-World");

		assertThat(h.recordedTimeouts()).containsExactly(
				Duration.ofMillis(600),
				Duration.ofMillis(350)
		);
		assertThat(h.recordedSleeps()).containsExactly(250L);
		h.server().verify();
	}

	@Test
	void commitListing409ConflictHandledBeforeGenericClientErrorMapping() {
		TestHarness h = createHarness(2, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/empty/commits?sha=main&per_page=100&page=1"))
				.andRespond(withStatus(HttpStatus.CONFLICT));

		assertThatThrownBy(() -> h.client().listCommits("octocat", "empty", "main", 1, 100))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(apiEx.getCode()).isEqualTo(RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY);
				});
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 401, 403, 404, 409, 422, 500 })
	void doesNotRetryNonRetryableStatuses(int status) {
		TestHarness h = createHarness(3, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withStatus(HttpStatus.valueOf(status)));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
					switch (status) {
						case 401 -> assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_AUTH_ERROR);
						case 403 -> assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_ACCESS_FORBIDDEN);
						case 404 -> assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_RESOURCE_NOT_FOUND);
						default -> assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					}
				});
		assertThat(h.recordedSleeps()).isEmpty();
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"https://evil.example.com/users/octocat/repos?page=2",
			"http://api.github.com/users/octocat/repos?page=2",
			"https://api.github.com:8443/users/octocat/repos?page=2",
			"https://user@api.github.com/users/octocat/repos?page=2"
	})
	void rejectsOffHostOrUserinfoLinkHeaderWithoutSendingFollowUpRequest(String badNextUrl) {
		TestHarness h = createHarness(0, 10_000, 30_000);
		HttpHeaders headers = new HttpHeaders();
		headers.add(HttpHeaders.LINK, "<" + badNextUrl + ">; rel=\"next\"");

		h.server().expect(requestTo(
						BASE_URL + "/users/octocat/repos?type=owner&sort=updated&direction=desc&per_page=30&page=1"))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).headers(headers));

		assertThatThrownBy(() -> h.client().listUserRepositories("octocat", 1, 30))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"",
			"{not-valid-json",
			"{\"id\":\"not-a-number\",\"name\":\"Hello-World\"}"
	})
	void translatesNullBodyMalformedJsonAndTypeMismatchTo502WithoutLeakingDetails(String body) {
		TestHarness h = createHarness(0, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getMessage()).isEqualTo("GitHub API returned an invalid response");
					assertThat(apiEx.getMessage()).doesNotContain("not-valid-json");
					assertThat(apiEx.getMessage()).doesNotContain("not-a-number");
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		h.server().verify();
	}

	@Test
	void mapsResourceAccessExceptionTo504Timeout() {
		TestHarness h = createHarness(1, 10_000, 30_000);
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World"))
				.andRespond(withException(new java.net.SocketTimeoutException("Read timed out")));

		assertThatThrownBy(() -> h.client().getRepository("octocat", "Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_TIMEOUT);
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		h.server().verify();
	}

	@Test
	void productionCreateAttemptClientBuildsRestClientWithSharedHttpClient() {
		GitHubProperties gitHubProps = new GitHubProperties(BASE_URL, TEST_TOKEN, 5_000, 10_000);
		HttpProperties httpProps = new HttpProperties(3, 30_000);
		GitHubClientConfig config = new GitHubClientConfig();

		HttpClient shared = config.githubHttpClient(gitHubProps, httpProps);
		RestClient.Builder builder = config.githubRestClientBuilder(gitHubProps);
		RestClient attemptClient = GitHubClientConfig.createAttemptClient(builder, shared, Duration.ofMillis(1_500));

		assertThat(shared.connectTimeout()).contains(Duration.ofMillis(5_000));
		assertThat(attemptClient).isNotNull();
	}

	@Test
	void validateAllowedOriginRejectsOffHostAndUserinfo() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		assertThatThrownBy(() -> h.client().validateAllowedOrigin("https://user@api.github.com/repos/a/b"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getCode())
						.isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR));
		assertThatThrownBy(() -> h.client().validateAllowedOrigin("https://evil.example.com/repos/a/b"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getCode())
						.isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR));
	}

	@Test
	void getCommitSendsRequiredHeadersAndDeserializesStatsAndFilesIncludingMissingPatch() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		String sha = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
		String json = """
				{
				  "sha": "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d",
				  "stats": { "total": 12, "additions": 9, "deletions": 3 },
				  "files": [
				    {
				      "filename": "src/Main.java",
				      "status": "modified",
				      "additions": 7,
				      "deletions": 3,
				      "changes": 10,
				      "patch": "@@ -1,3 +1,7 @@\\n+line"
				    },
				    {
				      "filename": "assets/logo.png",
				      "status": "added",
				      "additions": 2,
				      "deletions": 0,
				      "changes": 2
				    }
				  ]
				}
				""";

		HttpHeaders responseHeaders = new HttpHeaders();
		responseHeaders.setETag("\"commit-etag-1\"");
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits/" + sha))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_TOKEN))
				.andExpect(header(HttpHeaders.ACCEPT, "application/vnd.github+json"))
				.andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
				.andExpect(header(HttpHeaders.USER_AGENT, "git-to-cv"))
				.andRespond(withSuccess(json, MediaType.APPLICATION_JSON).headers(responseHeaders));

		GitHubResponse<GitHubCommitDetailResponse> response = h.client().getCommit("octocat", "Hello-World", sha);

		assertThat(response.notModified()).isFalse();
		assertThat(response.etag()).isEqualTo("\"commit-etag-1\"");
		GitHubCommitDetailResponse body = response.body();
		assertThat(body).isNotNull();
		assertThat(body.sha()).isEqualTo(sha);
		assertThat(body.stats().total()).isEqualTo(12);
		assertThat(body.stats().additions()).isEqualTo(9);
		assertThat(body.stats().deletions()).isEqualTo(3);
		assertThat(body.files()).hasSize(2);
		GitHubCommitFile first = body.files().get(0);
		assertThat(first.filename()).isEqualTo("src/Main.java");
		assertThat(first.status()).isEqualTo("modified");
		assertThat(first.patch()).isEqualTo("@@ -1,3 +1,7 @@\n+line");
		GitHubCommitFile second = body.files().get(1);
		assertThat(second.filename()).isEqualTo("assets/logo.png");
		assertThat(second.patch()).isNull();
		h.server().verify();
	}

	@Test
	void getCommitSendsIfNoneMatchAndHandles304NotModified() {
		TestHarness h = createHarness(0, 10_000, 30_000);
		String sha = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
		HttpHeaders responseHeaders = new HttpHeaders();
		responseHeaders.setETag("\"cached-etag\"");

		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits/" + sha))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header(HttpHeaders.IF_NONE_MATCH, "\"cached-etag\""))
				.andRespond(withStatus(HttpStatus.NOT_MODIFIED).headers(responseHeaders));

		GitHubResponse<GitHubCommitDetailResponse> response =
				h.client().getCommit("octocat", "Hello-World", sha, "\"cached-etag\"");

		assertThat(response.notModified()).isTrue();
		assertThat(response.body()).isNull();
		assertThat(response.etag()).isEqualTo("\"cached-etag\"");
		h.server().verify();
	}

	@Test
	void getCommitMaps409ConflictTo502UpstreamErrorInsteadOfEmptyRepository() {
		TestHarness h = createHarness(2, 10_000, 30_000);
		String sha = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits/" + sha))
				.andRespond(withStatus(HttpStatus.CONFLICT));

		assertThatThrownBy(() -> h.client().getCommit("octocat", "Hello-World", sha))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getCode()).isNotEqualTo(RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY);
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		assertThat(h.recordedSleeps()).isEmpty();
		h.server().verify();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "{not-valid-json" })
	void getCommitMapsEmptyBodyAndMalformedJsonTo502WithoutLeakingDetails(String body) {
		TestHarness h = createHarness(0, 10_000, 30_000);
		String sha = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
		h.server().expect(requestTo(BASE_URL + "/repos/octocat/Hello-World/commits/" + sha))
				.andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> h.client().getCommit("octocat", "Hello-World", sha))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getMessage()).isEqualTo("GitHub API returned an invalid response");
					assertThat(apiEx.getMessage()).doesNotContain("not-valid-json");
					assertThat(apiEx.getMessage()).doesNotContain(TEST_TOKEN);
				});
		h.server().verify();
	}
}
