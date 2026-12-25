package org.example.backend.service.impl;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.example.backend.config.ScanProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.response.AuthorCandidateResponse;
import org.example.backend.model.dto.response.AuthorDiscoveryResponse;
import org.example.backend.model.dto.response.PagedRepositoriesResponse;
import org.example.backend.model.dto.response.RepositoryDetailsResponse;
import org.example.backend.model.enums.AuthorType;
import org.example.backend.service.GitHubClient;
import org.example.backend.service.GitHubClient.GitHubCommit;
import org.example.backend.service.GitHubClient.GitHubCommitAuthor;
import org.example.backend.service.GitHubClient.GitHubCommitDetail;
import org.example.backend.service.GitHubClient.GitHubCommitParent;
import org.example.backend.service.GitHubClient.GitHubRepository;
import org.example.backend.service.GitHubClient.GitHubResponse;
import org.example.backend.service.GitHubClient.GitHubUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class GitHubDiscoveryServiceImplTest {

	private static final Instant UPDATED_AT = Instant.parse("2026-12-20T08:15:30Z");

	private final GitHubClient gitHubClient = mock(GitHubClient.class);

	private GitHubDiscoveryServiceImpl serviceWithLimit(int authorDiscoveryLimit) {
		return new GitHubDiscoveryServiceImpl(gitHubClient, new ScanProperties(100, authorDiscoveryLimit));
	}

	private static GitHubRepository repo(Long id, String owner, String name, String defaultBranch,
			boolean fork, boolean archived, Boolean isPrivate) {
		return new GitHubRepository(
				id,
				name,
				owner + "/" + name,
				owner != null ? new GitHubUser(owner) : null,
				defaultBranch,
				"https://github.com/" + owner + "/" + name,
				"desc",
				"Java",
				fork,
				archived,
				isPrivate,
				UPDATED_AT
		);
	}

	private static GitHubCommit commit(String sha, String login, String name, String email, int parentCount) {
		List<GitHubCommitParent> parents = new ArrayList<>();
		for (int i = 0; i < parentCount; i++) {
			parents.add(new GitHubCommitParent("p" + i));
		}
		return new GitHubCommit(
				sha,
				login != null ? new GitHubUser(login) : null,
				new GitHubCommitDetail(new GitHubCommitAuthor(name, email, null), null),
				parents
		);
	}

	@Test
	void listOwnedRepositoriesIncludesForksAndArchivedFiltersPrivateAndSetsHasNext() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		List<GitHubRepository> repos = List.of(
				repo(1L, "octocat", "public-fork", "main", true, false, false),
				repo(2L, "octocat", "secret-repo", "main", false, false, true),
				repo(3L, "octocat", "public-archived", "master", false, true, false)
		);
		when(gitHubClient.listUserRepositories("octocat", 1, 30))
				.thenReturn(new GitHubResponse<>(repos, "\"e1\"", false, "https://api.github.com/next"));

		PagedRepositoriesResponse result = service.listOwnedRepositories("octocat", 1, 30);

		assertThat(result.username()).isEqualTo("octocat");
		assertThat(result.page()).isEqualTo(1);
		assertThat(result.perPage()).isEqualTo(30);
		assertThat(result.hasNext()).isTrue();
		assertThat(result.repositories()).hasSize(2);
		assertThat(result.repositories()).extracting("name")
				.containsExactly("public-fork", "public-archived");
		assertThat(result.repositories().get(0).isFork()).isTrue();
		assertThat(result.repositories().get(1).isArchived()).isTrue();
	}

	@Test
	void listOwnedRepositoriesSetsHasNextFalseAndRejectsNullVisibility() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.listUserRepositories("octocat", 2, 30))
				.thenReturn(new GitHubResponse<>(
						List.of(repo(1L, "octocat", "public-repo", "main", false, false, false)),
						null,
						false,
						null
				));
		assertThat(service.listOwnedRepositories("octocat", 2, 30).hasNext()).isFalse();

		when(gitHubClient.listUserRepositories("octocat", 1, 30))
				.thenReturn(new GitHubResponse<>(
						List.of(repo(1L, "octocat", "unknown-vis", "main", false, false, null)),
						null,
						false,
						null
				));
		assertThatThrownBy(() -> service.listOwnedRepositories("octocat", 1, 30))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
				});
	}

	@Test
	void resolveRepositoryTranslatesInvalidUrlAndReturnsActualDefaultBranchWithoutListingCommits() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);

		assertThatThrownBy(() -> service.resolveRepository("http://github.com/octocat/Hello-World"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.INVALID_REPOSITORY_URL);
				});

		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(
						repo(1296269L, "octocat", "Hello-World", "develop", false, false, false),
						null,
						false,
						null
				));

		RepositoryDetailsResponse details = service.resolveRepository("https://github.com/octocat/Hello-World.git");
		assertThat(details.githubRepoId()).isEqualTo(1296269L);
		assertThat(details.defaultBranch()).isEqualTo("develop");
		verify(gitHubClient).getRepository("octocat", "Hello-World");
		verifyNoMoreInteractions(gitHubClient);
	}

	@Test
	void resolveRepositoryPreservesNullDefaultBranchRejectsPrivateAndMalformed() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);

		when(gitHubClient.getRepository("octocat", "empty"))
				.thenReturn(new GitHubResponse<>(
						repo(10L, "octocat", "empty", "   ", false, false, false),
						null,
						false,
						null
				));
		assertThat(service.resolveRepository("https://github.com/octocat/empty").defaultBranch()).isNull();

		when(gitHubClient.getRepository("octocat", "secret"))
				.thenReturn(new GitHubResponse<>(
						repo(11L, "octocat", "secret", "main", false, false, true),
						null,
						false,
						null
				));
		assertThatThrownBy(() -> service.resolveRepository("https://github.com/octocat/secret"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));

		when(gitHubClient.getRepository("octocat", "bad"))
				.thenReturn(new GitHubResponse<>(
						repo(null, "octocat", "bad", "main", false, false, false),
						null,
						false,
						null
				));
		assertThatThrownBy(() -> service.resolveRepository("https://github.com/octocat/bad"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));

		when(gitHubClient.getRepository("octocat", "null-vis"))
				.thenReturn(new GitHubResponse<>(
						repo(12L, "octocat", "null-vis", "main", false, false, null),
						null,
						false,
						null
				));
		assertThatThrownBy(() -> service.resolveRepository("https://github.com/octocat/null-vis"))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	void discoverAuthorsReturnsEmptyWithoutCallingListCommitsWhenDefaultBranchNullOrBlank(String branch) {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "empty"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "empty", branch, false, false, false),
						null,
						false,
						null
				));

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "empty");

		assertThat(result.defaultBranch()).isNull();
		assertThat(result.scannedCommits()).isZero();
		assertThat(result.excludedMergeCommits()).isZero();
		assertThat(result.truncated()).isFalse();
		assertThat(result.authors()).isEmpty();
		verify(gitHubClient).getRepository("octocat", "empty");
		verifyNoMoreInteractions(gitHubClient);
	}

	@Test
	void discoverAuthorsCapsAtThreeHundredCommitsAndMarksTruncated() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "big"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "big", "main", false, false, false),
						null,
						false,
						null
				));

		for (int page = 1; page <= 3; page++) {
			List<GitHubCommit> commits = new ArrayList<>();
			for (int i = 0; i < 100; i++) {
				commits.add(commit("p" + page + "-" + i, "octocat", "Octo", "octo@example.com", 1));
			}
			when(gitHubClient.listCommits("octocat", "big", "main", page, 100))
					.thenReturn(new GitHubResponse<>(commits, null, false,
							"https://api.github.com/repos/octocat/big/commits?page=" + (page + 1)));
		}

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "big");

		assertThat(result.scannedCommits()).isEqualTo(300);
		assertThat(result.truncated()).isTrue();
		assertThat(result.authors()).containsExactly(
				new AuthorCandidateResponse(AuthorType.GITHUB_ACCOUNT, "octocat", "octocat", 300)
		);
		verify(gitHubClient).listCommits("octocat", "big", "main", 3, 100);
	}

	@Test
	void discoverAuthorsHandlesNonMultipleOfHundredLimitAndMarksTruncated() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(250);
		when(gitHubClient.getRepository("octocat", "medium"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "medium", "main", false, false, false),
						null,
						false,
						null
				));

		for (int page = 1; page <= 3; page++) {
			List<GitHubCommit> commits = new ArrayList<>();
			for (int i = 0; i < 100; i++) {
				commits.add(commit("p" + page + "-" + i, "octocat", "Octo", "octo@example.com", 1));
			}
			String nextUrl = page < 3 ? "https://api.github.com/repos/octocat/medium/commits?page=" + (page + 1) : null;
			when(gitHubClient.listCommits("octocat", "medium", "main", page, 100))
					.thenReturn(new GitHubResponse<>(commits, null, false, nextUrl));
		}

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "medium");

		assertThat(result.scannedCommits()).isEqualTo(250);
		assertThat(result.truncated()).isTrue();
		assertThat(result.authors()).containsExactly(
				new AuthorCandidateResponse(AuthorType.GITHUB_ACCOUNT, "octocat", "octocat", 250)
		);
	}

	@Test
	void discoverAuthorsStopsEarlyWhenNoNextLinkOrEmptyPage() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "small"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "small", "main", false, false, false),
						null,
						false,
						null
				));
		when(gitHubClient.listCommits("octocat", "small", "main", 1, 100))
				.thenReturn(new GitHubResponse<>(List.of(), null, false, "https://api.github.com/next"));

		AuthorDiscoveryResponse emptyPage = service.discoverAuthors("octocat", "small");
		assertThat(emptyPage.scannedCommits()).isZero();
		assertThat(emptyPage.truncated()).isFalse();

		when(gitHubClient.listCommits("octocat", "small", "main", 1, 100))
				.thenReturn(new GitHubResponse<>(
						List.of(commit("c1", "octocat", "Octo", "o@e.com", 0)),
						null,
						false,
						null
				));

		AuthorDiscoveryResponse singlePage = service.discoverAuthors("octocat", "small");
		assertThat(singlePage.scannedCommits()).isEqualTo(1);
		assertThat(singlePage.truncated()).isFalse();
	}

	@Test
	void discoverAuthorsExcludesMergeCommitsAndMissingParentsWithoutFabricating() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "history"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "history", "main", false, false, false),
						null,
						false,
						null
				));

		GitHubCommit nullParents = new GitHubCommit("c-null-parents", new GitHubUser("ghost"),
				new GitHubCommitDetail(new GitHubCommitAuthor("Ghost", "g@e.com", null), null), null);
		List<GitHubCommit> commits = new ArrayList<>();
		commits.add(commit("c-init", "alice", "Alice", "a@e.com", 0));
		commits.add(commit("c-normal", "alice", "Alice", "a@e.com", 1));
		commits.add(commit("c-merge", "bob", "Bob", "b@e.com", 2));
		commits.add(nullParents);
		commits.add(null);

		when(gitHubClient.listCommits("octocat", "history", "main", 1, 100))
				.thenReturn(new GitHubResponse<>(commits, null, false, null));

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "history");

		assertThat(result.scannedCommits()).isEqualTo(5);
		assertThat(result.excludedMergeCommits()).isEqualTo(1);
		assertThat(result.authors()).containsExactly(
				new AuthorCandidateResponse(AuthorType.GITHUB_ACCOUNT, "alice", "alice", 2)
		);
	}

	@Test
	void discoverAuthorsHandlesAllUnlinkedCombinationsCollisionPreventionAndFirstSeenNonBlankName() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "authors"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "authors", "main", false, false, false),
						null,
						false,
						null
				));

		List<GitHubCommit> commits = List.of(
				// Linked account alex
				commit("c1", "Alex", "Different Display Name", "linked@example.com", 1),
				// Collision check: email-only "alex" vs name-only "alex" vs linked "alex"
				commit("c2", null, "   ", "alex", 1),
				commit("c3", null, "alex", null, 1),
				// Neither name nor email (including null commit detail)
				commit("c4", null, "  ", "  ", 1),
				new GitHubCommit("c5", null, null, List.of(new GitHubCommitParent("p0"))),
				// Same normalized email: blank name first, then first-seen non-blank name, then another name
				commit("c6", null, " ", "JANE@EXAMPLE.COM", 1),
				commit("c7", null, "  Jane   Doe  ", "jane@example.com", 1),
				commit("c8", null, "Jane D.", " jane@example.com ", 1),
				// Name only (normalized whitespace deduplication)
				commit("c9", null, "  Bob  Smith ", null, 1),
				commit("c10", null, "bob smith", " ", 1),
				// Unlinked name matching linked login "Alex" stays separate
				commit("c11", null, "alex", " ", 1)
		);

		when(gitHubClient.listCommits("octocat", "authors", "main", 1, 100))
				.thenReturn(new GitHubResponse<>(commits, null, false, null));

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "authors");

		assertThat(result.authors()).containsExactly(
				new AuthorCandidateResponse(AuthorType.GITHUB_ACCOUNT, "Alex", "Alex", 1),
				new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "Jane Doe", 3),
				new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "alex", 2),
				new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "Bob Smith", 2),
				new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "Unknown author", 2),
				new AuthorCandidateResponse(AuthorType.UNLINKED_GIT_AUTHOR, null, "Unknown author", 1)
		);
	}

	@Test
	void discoverAuthorsHandlesEmptyRepository409() {
		GitHubDiscoveryServiceImpl service = serviceWithLimit(300);
		when(gitHubClient.getRepository("octocat", "empty"))
				.thenReturn(new GitHubResponse<>(
						repo(1L, "octocat", "empty", "main", false, false, false),
						null,
						false,
						null
				));
		when(gitHubClient.listCommits("octocat", "empty", "main", 1, 100))
				.thenThrow(new GitHubApiException(
						HttpStatus.CONFLICT,
						RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY,
						"GitHub repository is empty"
				));

		AuthorDiscoveryResponse result = service.discoverAuthors("octocat", "empty");

		assertThat(result.defaultBranch()).isEqualTo("main");
		assertThat(result.scannedCommits()).isZero();
		assertThat(result.excludedMergeCommits()).isZero();
		assertThat(result.truncated()).isFalse();
		assertThat(result.authors()).isEmpty();
	}
}
