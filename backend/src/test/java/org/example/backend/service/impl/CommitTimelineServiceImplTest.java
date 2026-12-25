package org.example.backend.service.impl;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.example.backend.config.ScanProperties;
import org.example.backend.exception.ApiException;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.request.ScanTimelineRequest;
import org.example.backend.model.dto.response.CommitTimelineItemResponse;
import org.example.backend.model.dto.response.CommitTimelineResponse;
import org.example.backend.model.entities.RepositoryEntity;
import org.example.backend.model.enums.AuthorType;
import org.example.backend.repository.CommitJpaRepository;
import org.example.backend.repository.RepositoryJpaRepository;
import org.example.backend.service.GitHubClient;
import org.example.backend.service.GitHubClient.GitHubCommit;
import org.example.backend.service.GitHubClient.GitHubCommitAuthor;
import org.example.backend.service.GitHubClient.GitHubCommitDetail;
import org.example.backend.service.GitHubClient.GitHubCommitParent;
import org.example.backend.service.GitHubClient.GitHubRepository;
import org.example.backend.service.GitHubClient.GitHubResponse;
import org.example.backend.service.GitHubClient.GitHubUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CommitTimelineServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");
	private static final Instant UPDATED_AT = Instant.parse("2026-12-20T08:00:00Z");
	private static final String SHA_1 = "1".repeat(40);
	private static final String SHA_2 = "2".repeat(40);
	private static final String SHA_3 = "3".repeat(40);

	private final GitHubClient gitHubClient = mock(GitHubClient.class);
	private final RepositoryJpaRepository repositoryJpaRepository = mock(RepositoryJpaRepository.class);
	private final CommitJpaRepository commitJpaRepository = mock(CommitJpaRepository.class);
	private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
	private final Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUpTransactionTemplate() {
		when(transactionTemplate.execute(any(TransactionCallback.class)))
				.thenAnswer(invocation -> {
					TransactionCallback<?> callback = invocation.getArgument(0);
					return callback.doInTransaction(null);
				});
	}

	private CommitTimelineServiceImpl service(int timelineLimit, int authorDiscoveryLimit) {
		return new CommitTimelineServiceImpl(
				gitHubClient,
				new ScanProperties(timelineLimit, authorDiscoveryLimit),
				repositoryJpaRepository,
				commitJpaRepository,
				transactionTemplate,
				fixedClock
		);
	}

	private void stubPersistedRepo(long githubRepoId, long internalId) {
		RepositoryEntity entity = new RepositoryEntity();
		entity.setId(internalId);
		entity.setGithubRepoId(githubRepoId);
		when(repositoryJpaRepository.findByGithubRepoId(githubRepoId)).thenReturn(Optional.of(entity));
	}

	private static GitHubRepository repo(Long id, String branch, Boolean isPrivate) {
		return new GitHubRepository(
				id, "Hello-World", "octocat/Hello-World", new GitHubUser("octocat"),
				branch, "https://github.com/octocat/Hello-World", "desc", "Java",
				false, false, isPrivate, UPDATED_AT
		);
	}

	private static GitHubCommit commit(String sha, String login, String name, String email,
			String date, String message, int parentCount) {
		List<GitHubCommitParent> parents = new ArrayList<>();
		for (int i = 0; i < parentCount; i++) {
			parents.add(new GitHubCommitParent("p" + i));
		}
		return new GitHubCommit(
				sha,
				login != null ? new GitHubUser(login) : null,
				new GitHubCommitDetail(new GitHubCommitAuthor(name, email, date), message),
				parents
		);
	}

	@Test
	void unfilteredScanFetchesSinglePageOutsideTransactionPersistsAtomicallyAndPreservesOrderAndRawMessage() {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(repo(1296269L, "develop", false), null, false, null));
		stubPersistedRepo(1296269L, 42L);

		String rawMessage = "  Keep indentation\n\nBody  ";
		List<GitHubCommit> page = List.of(
				commit(SHA_2, "octocat", "  The   Octocat ", " OCTO@EXAMPLE.COM ",
						"2026-12-20T08:15:30Z", rawMessage, 2),
				commit(SHA_1, null, "Jane Doe", "jane@example.com", "not-a-date", "Initial", 0)
		);
		when(gitHubClient.listCommits("octocat", "Hello-World", "develop", null, 1, 100, null))
				.thenReturn(new GitHubResponse<>(page, null, false, "https://api.github.com/next"));

		CommitTimelineResponse result = service.scanTimeline("octocat", "Hello-World", new ScanTimelineRequest("   ", " "));

		assertThat(result.repositoryId()).isEqualTo(42L);
		assertThat(result.githubRepoId()).isEqualTo(1296269L);
		assertThat(result.defaultBranch()).isEqualTo("develop");
		assertThat(result.filterType()).isNull();
		assertThat(result.authorFilter()).isNull();
		assertThat(result.scannedCommits()).isEqualTo(2);
		assertThat(result.skippedMergeCommits()).isEqualTo(1);
		assertThat(result.truncated()).isTrue();
		assertThat(result.commits()).extracting(CommitTimelineItemResponse::sha).containsExactly(SHA_2, SHA_1);
		assertThat(result.commits().get(0).isSkipped()).isTrue();
		assertThat(result.commits().get(0).message()).isEqualTo(rawMessage);
		assertThat(result.commits().get(0).authorName()).isEqualTo("The Octocat");
		assertThat(result.commits().get(1).committedAt()).isNull();
		assertThat(result.commits().get(1).parentCount()).isZero();
		assertThat(result.commits().get(1).isSkipped()).isFalse();

		var order = inOrder(gitHubClient, transactionTemplate, repositoryJpaRepository, commitJpaRepository);
		order.verify(gitHubClient).getRepository("octocat", "Hello-World");
		order.verify(gitHubClient).listCommits("octocat", "Hello-World", "develop", null, 1, 100, null);
		order.verify(transactionTemplate).execute(any());
		order.verify(repositoryJpaRepository).upsertRepository(
				eq(1296269L), eq("octocat"), eq("Hello-World"), eq("octocat/Hello-World"), eq("develop"),
				eq("https://github.com/octocat/Hello-World"), eq("desc"), eq("Java"),
				eq(false), eq(false), eq(UPDATED_AT), eq(NOW), eq(NOW)
		);
		order.verify(commitJpaRepository).upsertCommit(
				42L, SHA_2, "octocat", "The Octocat", "octo@example.com",
				Instant.parse("2026-12-20T08:15:30Z"), rawMessage, 2, true, NOW
		);
		order.verify(commitJpaRepository).upsertCommit(
				42L, SHA_1, null, "Jane Doe", "jane@example.com", null, "Initial", 0, false, NOW
		);
		verify(commitJpaRepository, never()).findByRepositoryIdOrderByCommittedAtDesc(any());
	}

	@Test
	void linkedAuthorLoginUsesSinglePageAndPassesAuthorQueryParam() {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(repo(1L, "main", false), null, false, null));
		stubPersistedRepo(1L, 10L);
		when(gitHubClient.listCommits("octocat", "Hello-World", "main", "octocat", 1, 100, null))
				.thenReturn(new GitHubResponse<>(
						List.of(commit(SHA_1, "octocat", "Octo", "o@e.com", "2026-12-20T08:00:00Z", "msg", 1)),
						null, false, null
				));

		CommitTimelineResponse result = service.scanTimeline(
				"octocat", "Hello-World", new ScanTimelineRequest("octocat", "  ")
		);

		assertThat(result.filterType()).isEqualTo(AuthorType.GITHUB_ACCOUNT);
		assertThat(result.authorFilter()).isEqualTo("octocat");
		assertThat(result.truncated()).isFalse();
		assertThat(result.commits()).hasSize(1);
		verify(gitHubClient).listCommits("octocat", "Hello-World", "main", "octocat", 1, 100, null);
	}

	@Test
	void unlinkedAuthorScanRespectsRemainingPageSizeFiltersStrictlyUnlinkedAndTracksCounters() {
		CommitTimelineServiceImpl service = service(100, 250);
		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(repo(1L, "main", false), null, false, null));
		stubPersistedRepo(1L, 10L);

		List<GitHubCommit> page1 = new ArrayList<>();
		page1.add(commit(SHA_1, null, "  Jane   Doe ", "jane@example.com", "2026-12-20T08:00:00Z", "Match 1", 2));
		page1.add(commit(SHA_2, "janedoe", "Jane Doe", "linked@example.com", "2026-12-20T07:00:00Z", "Linked", 1));
		page1.add(commit(SHA_3, null, null, "no-name@example.com", null, "No name", 1));
		while (page1.size() < 100) {
			page1.add(commit("a".repeat(38) + String.format("%02d", page1.size()),
					null, "Other", "o@e.com", null, "Other", 1));
		}

		List<GitHubCommit> page2 = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			page2.add(commit("b".repeat(38) + String.format("%02d", i), null, "Other", "o@e.com", null, "Other", 1));
		}
		List<GitHubCommit> page3 = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			String name = (i == 49) ? "jane doe" : "Other";
			page3.add(commit("c".repeat(38) + String.format("%02d", i), null, name, "o@e.com", null, "P3", 1));
		}

		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 1, 100, null))
				.thenReturn(new GitHubResponse<>(page1, null, false, "https://api.github.com/p2"));
		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 2, 100, null))
				.thenReturn(new GitHubResponse<>(page2, null, false, "https://api.github.com/p3"));
		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 3, 50, null))
				.thenReturn(new GitHubResponse<>(page3, null, false, "https://api.github.com/p4"));

		CommitTimelineResponse result = service.scanTimeline(
				"octocat", "Hello-World", new ScanTimelineRequest(null, "  JANE  doe ")
		);

		assertThat(result.filterType()).isEqualTo(AuthorType.UNLINKED_GIT_AUTHOR);
		assertThat(result.authorFilter()).isEqualTo("JANE doe");
		assertThat(result.scannedCommits()).isEqualTo(250);
		assertThat(result.skippedMergeCommits()).isEqualTo(1);
		assertThat(result.truncated()).isTrue();
		assertThat(result.commits()).hasSize(2);
		assertThat(result.commits().get(0).sha()).isEqualTo(SHA_1);
		assertThat(result.commits().get(1).sha()).isEqualTo("c".repeat(38) + "49");
		verify(gitHubClient).listCommits("octocat", "Hello-World", "main", null, 3, 50, null);
	}

	@Test
	void rejectsWhenBothFiltersRemainNonBlank() {
		CommitTimelineServiceImpl service = service(100, 300);

		assertThatThrownBy(() -> service.scanTimeline(
				"octocat", "Hello-World", new ScanTimelineRequest("octocat", "Jane Doe")))
				.isInstanceOf(ApiException.class)
				.satisfies(ex -> {
					ApiException apiEx = (ApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
					assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
				});
		verifyNoInteractions(gitHubClient, transactionTemplate, repositoryJpaRepository, commitJpaRepository);
	}

	@Test
	void skipsMalformedCommitsAndHandlesMissingNestedCommitObjects() {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(repo(1L, "main", false), null, false, null));
		stubPersistedRepo(1L, 10L);

		List<GitHubCommit> page = new ArrayList<>();
		page.add(null);
		page.add(new GitHubCommit("   ", null, null, List.of()));
		page.add(new GitHubCommit("x".repeat(41), null, null, List.of()));
		page.add(new GitHubCommit(SHA_1, null, null, null));
		page.add(new GitHubCommit(SHA_2, null, null, List.of(new GitHubCommitParent("p0"))));

		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 1, 100, null))
				.thenReturn(new GitHubResponse<>(page, null, false, null));

		CommitTimelineResponse result = service.scanTimeline("octocat", "Hello-World", null);

		assertThat(result.scannedCommits()).isEqualTo(5);
		assertThat(result.skippedMergeCommits()).isZero();
		assertThat(result.commits()).hasSize(1);
		assertThat(result.commits().getFirst().sha()).isEqualTo(SHA_2);
		assertThat(result.commits().getFirst().authorName()).isNull();
		assertThat(result.commits().getFirst().committedAt()).isNull();
		assertThat(result.commits().getFirst().message()).isNull();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	void blankDefaultBranchPersistsRepositoryAndReturnsEmptyTimelineWithoutListingCommits(String branch) {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "empty"))
				.thenReturn(new GitHubResponse<>(repo(99L, branch, false), null, false, null));
		stubPersistedRepo(99L, 5L);

		CommitTimelineResponse result = service.scanTimeline("octocat", "empty", null);

		assertThat(result.repositoryId()).isEqualTo(5L);
		assertThat(result.defaultBranch()).isNull();
		assertThat(result.commits()).isEmpty();
		assertThat(result.scannedCommits()).isZero();
		assertThat(result.truncated()).isFalse();
		verify(repositoryJpaRepository).upsertRepository(
				eq(99L), eq("octocat"), eq("Hello-World"), eq("octocat/Hello-World"), eq(null),
				any(), any(), any(), eq(false), eq(false), any(), eq(NOW), eq(NOW)
		);
		verify(gitHubClient, never()).listCommits(any(), any(), any(), any(), any(Integer.class), any(Integer.class), any());
	}

	@Test
	void emptyRepository409PersistsRepositoryAndReturnsEmptyTimeline() {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "empty"))
				.thenReturn(new GitHubResponse<>(repo(99L, "main", false), null, false, null));
		stubPersistedRepo(99L, 5L);
		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 1, 100, null))
				.thenThrow(new GitHubApiException(
						HttpStatus.CONFLICT,
						RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY,
						"GitHub repository is empty"
				));

		CommitTimelineResponse result = service.scanTimeline("octocat", "empty", null);

		assertThat(result.repositoryId()).isEqualTo(5L);
		assertThat(result.commits()).isEmpty();
		verify(repositoryJpaRepository).upsertRepository(
				eq(99L), eq("octocat"), eq("Hello-World"), any(), eq("main"),
				any(), any(), any(), eq(false), eq(false), any(), eq(NOW), eq(NOW)
		);
	}

	@Test
	void failedUpstreamRequestDoesNotPersistOrUpdateLastScannedAt() {
		CommitTimelineServiceImpl service = service(100, 300);
		when(gitHubClient.getRepository("octocat", "Hello-World"))
				.thenReturn(new GitHubResponse<>(repo(1L, "main", false), null, false, null));
		when(gitHubClient.listCommits("octocat", "Hello-World", "main", null, 1, 100, null))
				.thenThrow(GitHubApiException.timeout());

		assertThatThrownBy(() -> service.scanTimeline("octocat", "Hello-World", null))
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> assertThat(((GitHubApiException) ex).getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT));

		verifyNoInteractions(transactionTemplate, repositoryJpaRepository, commitJpaRepository);
	}
}
