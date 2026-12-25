package org.example.backend.controller;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.example.backend.config.CorsProperties;
import org.example.backend.exception.ApiException;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.request.ScanTimelineRequest;
import org.example.backend.model.dto.response.CommitTimelineItemResponse;
import org.example.backend.model.dto.response.CommitTimelineResponse;
import org.example.backend.model.enums.AuthorType;
import org.example.backend.service.CommitTimelineService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CommitTimelineController.class)
@ActiveProfiles("test")
@EnableConfigurationProperties(CorsProperties.class)
class CommitTimelineControllerTest {

	private static final Instant COMMITTED_AT = Instant.parse("2026-12-20T08:15:30Z");

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private CommitTimelineService commitTimelineService;

	private static CommitTimelineResponse sampleResponse(AuthorType filterType, String authorFilter) {
		CommitTimelineItemResponse item = new CommitTimelineItemResponse(
				"7fd1a60b01f91b314f59955a4e4d4e80d8edf11d",
				"octocat",
				"The Octocat",
				COMMITTED_AT,
				"Merge pull request #6",
				2,
				true
		);
		return new CommitTimelineResponse(
				42L, 1296269L, "octocat", "Hello-World", "octocat/Hello-World",
				"master", "https://github.com/octocat/Hello-World",
				filterType, authorFilter, 100, 12, true, List.of(item)
		);
	}

	@Test
	void scanTimelineAcceptsAbsentBodyAndDelegatesNullRequestWithoutExposingEmail() throws Exception {
		when(commitTimelineService.scanTimeline(eq("octocat"), eq("Hello-World"), isNull()))
				.thenReturn(sampleResponse(null, null));

		mockMvc.perform(post("/api/repositories/octocat/Hello-World/timeline/scan"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.repositoryId").value(42))
				.andExpect(jsonPath("$.githubRepoId").value(1296269))
				.andExpect(jsonPath("$.defaultBranch").value("master"))
				.andExpect(jsonPath("$.scannedCommits").value(100))
				.andExpect(jsonPath("$.skippedMergeCommits").value(12))
				.andExpect(jsonPath("$.truncated").value(true))
				.andExpect(jsonPath("$.commits[0].isSkipped").value(true))
				.andExpect(content().string(not(containsString("\"email\""))))
				.andExpect(content().string(not(containsString("\"authorEmail\""))));

		verify(commitTimelineService).scanTimeline("octocat", "Hello-World", null);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"authorLogin\":\"octocat\"}",
			"{\"authorLogin\":\"   \"}",
			"{\"authorName\":\"Jane Doe\"}",
			"{\"authorName\":\"  \"}",
			"{}"
	})
	void scanTimelineAcceptsValidRequestBodies(String body) throws Exception {
		when(commitTimelineService.scanTimeline(eq("my-org"), eq("my.repo_v2--beta"), any(ScanTimelineRequest.class)))
				.thenReturn(sampleResponse(AuthorType.GITHUB_ACCOUNT, "octocat"));

		mockMvc.perform(post("/api/repositories/my-org/my.repo_v2--beta/timeline/scan")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.repositoryId").value(42));
	}

	@ParameterizedTest
	@MethodSource("invalidPaths")
	void scanTimelineRejectsInvalidOwnerOrRepo(String owner, String repo) throws Exception {
		mockMvc.perform(post("/api/repositories/{owner}/{repo}/timeline/scan", owner, repo))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
	}

	private static Stream<Arguments> invalidPaths() {
		return Stream.of(
				Arguments.of("-bad", "repo"),
				Arguments.of("bad-", "repo"),
				Arguments.of("bad--owner", "repo"),
				Arguments.of("a".repeat(40), "repo"),
				Arguments.of("octocat", "b".repeat(101)),
				Arguments.of("octocat", "bad@repo")
		);
	}

	@Test
	void scanTimelineRejectsInvalidAuthorLoginAndOverlongAuthorName() throws Exception {
		mockMvc.perform(post("/api/repositories/octocat/Hello-World/timeline/scan")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"authorLogin\":\"bad--login\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

		mockMvc.perform(post("/api/repositories/octocat/Hello-World/timeline/scan")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"authorName\":\"" + "x".repeat(256) + "\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
	}

	@ParameterizedTest
	@MethodSource("serviceExceptions")
	void mapsServiceExceptionsToErrorResponse(ApiException ex, HttpStatus expectedStatus, String expectedCode)
			throws Exception {
		when(commitTimelineService.scanTimeline(eq("octocat"), eq("Hello-World"), any()))
				.thenThrow(ex);

		mockMvc.perform(post("/api/repositories/octocat/Hello-World/timeline/scan"))
				.andExpect(status().is(expectedStatus.value()))
				.andExpect(jsonPath("$.status").value(expectedStatus.value()))
				.andExpect(jsonPath("$.code").value(expectedCode))
				.andExpect(jsonPath("$.path").value("/api/repositories/octocat/Hello-World/timeline/scan"))
				.andExpect(jsonPath("$.timestamp").exists());
	}

	private static Stream<Arguments> serviceExceptions() {
		return Stream.of(
				Arguments.of(new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
						"Specify either authorLogin or authorName, not both"),
						HttpStatus.BAD_REQUEST, "VALIDATION_ERROR"),
				Arguments.of(GitHubApiException.resourceNotFound(), HttpStatus.NOT_FOUND,
						GitHubApiException.GITHUB_RESOURCE_NOT_FOUND),
				Arguments.of(GitHubApiException.rateLimited(), HttpStatus.TOO_MANY_REQUESTS,
						GitHubApiException.GITHUB_RATE_LIMITED),
				Arguments.of(GitHubApiException.upstreamError("GitHub API is temporarily unavailable"),
						HttpStatus.BAD_GATEWAY, GitHubApiException.GITHUB_UPSTREAM_ERROR),
				Arguments.of(GitHubApiException.timeout(), HttpStatus.GATEWAY_TIMEOUT,
						GitHubApiException.GITHUB_TIMEOUT)
		);
	}
}
