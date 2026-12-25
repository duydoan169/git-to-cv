package org.example.backend.controller;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.example.backend.config.CorsProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.response.AuthorCandidateResponse;
import org.example.backend.model.dto.response.AuthorDiscoveryResponse;
import org.example.backend.model.dto.response.PagedRepositoriesResponse;
import org.example.backend.model.dto.response.RepositoryDetailsResponse;
import org.example.backend.model.dto.response.RepositorySummaryResponse;
import org.example.backend.model.enums.AuthorType;
import org.example.backend.service.GitHubDiscoveryService;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(GitHubController.class)
@ActiveProfiles("test")
@EnableConfigurationProperties(CorsProperties.class)
class GitHubControllerTest {

	private static final Instant UPDATED_AT = Instant.parse("2026-12-20T08:15:30Z");

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GitHubDiscoveryService gitHubDiscoveryService;

	@Test
	void listUserRepositoriesReturnsPaginatedResponse() throws Exception {
		RepositorySummaryResponse repo = new RepositorySummaryResponse(
				1296269L, "octocat", "Hello-World", "octocat/Hello-World",
				"master", "https://github.com/octocat/Hello-World",
				"Demo", "Java", false, false, UPDATED_AT
		);
		when(gitHubDiscoveryService.listOwnedRepositories("octocat", 1, 30))
				.thenReturn(new PagedRepositoriesResponse("octocat", 1, 30, true, List.of(repo)));

		mockMvc.perform(get("/api/github/users/octocat/repositories"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.username").value("octocat"))
				.andExpect(jsonPath("$.page").value(1))
				.andExpect(jsonPath("$.perPage").value(30))
				.andExpect(jsonPath("$.hasNext").value(true))
				.andExpect(jsonPath("$.repositories[0].githubRepoId").value(1296269))
				.andExpect(jsonPath("$.repositories[0].defaultBranch").value("master"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "-leading", "trailing-", "double--hyphen" })
	void listUserRepositoriesRejectsInvalidUsername(String username) throws Exception {
		mockMvc.perform(get("/api/github/users/{username}/repositories", username))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
	}

	@Test
	void listUserRepositoriesRejectsOverlongUsernameAndInvalidPagination() throws Exception {
		mockMvc.perform(get("/api/github/users/{username}/repositories", "a".repeat(40)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

		mockMvc.perform(get("/api/github/users/octocat/repositories").param("page", "0"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

		mockMvc.perform(get("/api/github/users/octocat/repositories").param("perPage", "101"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
	}

	@Test
	void resolveRepositoryReturnsDetails() throws Exception {
		RepositoryDetailsResponse details = new RepositoryDetailsResponse(
				1296269L, "octocat", "Hello-World", "octocat/Hello-World",
				"develop", "https://github.com/octocat/Hello-World",
				"Demo", "Java", false, false, UPDATED_AT
		);
		when(gitHubDiscoveryService.resolveRepository("https://github.com/octocat/Hello-World"))
				.thenReturn(details);

		mockMvc.perform(post("/api/github/repositories/resolve")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"url\":\"https://github.com/octocat/Hello-World\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.githubRepoId").value(1296269))
				.andExpect(jsonPath("$.defaultBranch").value("develop"));
	}

	@Test
	void resolveRepositoryRejectsBlankAndInvalidUrl() throws Exception {
		mockMvc.perform(post("/api/github/repositories/resolve")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"url\":\"   \"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

		when(gitHubDiscoveryService.resolveRepository("http://github.com/octocat/Hello-World"))
				.thenThrow(GitHubApiException.invalidRepositoryUrl(
						"Only standard public GitHub repository URLs are supported"));

		mockMvc.perform(post("/api/github/repositories/resolve")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"url\":\"http://github.com/octocat/Hello-World\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value(GitHubApiException.INVALID_REPOSITORY_URL));
	}

	@Test
	void discoverAuthorsReturnsCandidatesWithoutEmailField() throws Exception {
		AuthorDiscoveryResponse response = new AuthorDiscoveryResponse(
				"my-org", "my.repo_v2--beta", "main", 25, 3, false,
				List.of(
						new AuthorCandidateResponse(AuthorType.GITHUB_ACCOUNT, "octocat", "octocat", 20),
						new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "Jane Developer", 2)
				)
		);
		when(gitHubDiscoveryService.discoverAuthors("my-org", "my.repo_v2--beta"))
				.thenReturn(response);

		mockMvc.perform(get("/api/github/repositories/my-org/my.repo_v2--beta/authors"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.defaultBranch").value("main"))
				.andExpect(jsonPath("$.authors[0].type").value("GITHUB_ACCOUNT"))
				.andExpect(jsonPath("$.authors[0].login").value("octocat"))
				.andExpect(jsonPath("$.authors[1].type").value("UNLINKED_GIT_AUTHOR"))
				.andExpect(jsonPath("$.authors[1].login").doesNotExist())
				.andExpect(content().string(not(containsString("\"email\""))));
	}

	@ParameterizedTest
	@MethodSource("invalidAuthorPaths")
	void discoverAuthorsRejectsInvalidOwnerOrRepo(String owner, String repo) throws Exception {
		mockMvc.perform(get("/api/github/repositories/{owner}/{repo}/authors", owner, repo))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
	}

	private static Stream<Arguments> invalidAuthorPaths() {
		return Stream.of(
				Arguments.of("-bad", "repo"),
				Arguments.of("bad-", "repo"),
				Arguments.of("bad--owner", "repo"),
				Arguments.of("a".repeat(40), "repo"),
				Arguments.of("octocat", "b".repeat(101)),
				Arguments.of("octocat", "bad@repo")
		);
	}

	@ParameterizedTest
	@MethodSource("gitHubApiErrors")
	void mapsGitHubApiExceptionsToErrorResponse(GitHubApiException ex, HttpStatus expectedStatus, String expectedCode)
			throws Exception {
		when(gitHubDiscoveryService.discoverAuthors("octocat", "Hello-World")).thenThrow(ex);

		mockMvc.perform(get("/api/github/repositories/octocat/Hello-World/authors"))
				.andExpect(status().is(expectedStatus.value()))
				.andExpect(jsonPath("$.status").value(expectedStatus.value()))
				.andExpect(jsonPath("$.code").value(expectedCode))
				.andExpect(jsonPath("$.path").value("/api/github/repositories/octocat/Hello-World/authors"))
				.andExpect(jsonPath("$.timestamp").exists());
	}

	private static Stream<Arguments> gitHubApiErrors() {
		return Stream.of(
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
