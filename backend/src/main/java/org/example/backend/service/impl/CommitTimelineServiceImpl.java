package org.example.backend.service.impl;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import org.example.backend.service.CommitTimelineService;
import org.example.backend.service.GitHubClient;
import org.example.backend.service.GitHubClient.GitHubCommit;
import org.example.backend.service.GitHubClient.GitHubCommitAuthor;
import org.example.backend.service.GitHubClient.GitHubCommitDetail;
import org.example.backend.service.GitHubClient.GitHubRepository;
import org.example.backend.service.GitHubClient.GitHubResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CommitTimelineServiceImpl implements CommitTimelineService {

	private static final Logger log = LoggerFactory.getLogger(CommitTimelineServiceImpl.class);
	private static final int MAX_SHA_LENGTH = 40;
	private static final int MAX_COMMITS_PER_PAGE = 100;
	private static final String INVALID_RESPONSE_MESSAGE = "GitHub API returned an invalid response";
	private static final String VALIDATION_ERROR_CODE = "VALIDATION_ERROR";

	private final GitHubClient gitHubClient;
	private final ScanProperties scanProperties;
	private final RepositoryJpaRepository repositoryJpaRepository;
	private final CommitJpaRepository commitJpaRepository;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;

	@Autowired
	public CommitTimelineServiceImpl(
			GitHubClient gitHubClient,
			ScanProperties scanProperties,
			RepositoryJpaRepository repositoryJpaRepository,
			CommitJpaRepository commitJpaRepository,
			TransactionTemplate transactionTemplate
	) {
		this(gitHubClient, scanProperties, repositoryJpaRepository, commitJpaRepository,
				transactionTemplate, Clock.systemUTC());
	}

	CommitTimelineServiceImpl(
			GitHubClient gitHubClient,
			ScanProperties scanProperties,
			RepositoryJpaRepository repositoryJpaRepository,
			CommitJpaRepository commitJpaRepository,
			TransactionTemplate transactionTemplate,
			Clock clock
	) {
		this.gitHubClient = gitHubClient;
		this.scanProperties = scanProperties;
		this.repositoryJpaRepository = repositoryJpaRepository;
		this.commitJpaRepository = commitJpaRepository;
		this.transactionTemplate = transactionTemplate;
		this.clock = clock;
	}

	@Override
	public CommitTimelineResponse scanTimeline(String owner, String repo, ScanTimelineRequest request) {
		String authorLogin = request != null ? normalizeBlankToNull(request.authorLogin()) : null;
		String authorName = request != null ? normalizeWhitespace(request.authorName()) : null;

		if (authorLogin != null && authorName != null) {
			throw new ApiException(
					HttpStatus.BAD_REQUEST,
					VALIDATION_ERROR_CODE,
					"Specify either authorLogin or authorName, not both"
			);
		}

		AuthorType filterType = null;
		String authorFilter = null;
		if (authorLogin != null) {
			filterType = AuthorType.GITHUB_ACCOUNT;
			authorFilter = authorLogin;
		} else if (authorName != null) {
			filterType = AuthorType.UNLINKED_GIT_AUTHOR;
			authorFilter = authorName;
		}

		// All GitHub network calls execute outside any database transaction.
		GitHubRepository resolved = fetchPublicRepository(owner, repo);
		String canonicalOwner = resolved.owner().login();
		String canonicalName = resolved.name();
		String defaultBranch = normalizeBlankToNull(resolved.defaultBranch());

		ScanResult scanResult;
		if (defaultBranch == null) {
			scanResult = new ScanResult(0, 0, false, List.of());
		} else if (filterType == AuthorType.UNLINKED_GIT_AUTHOR) {
			scanResult = scanForUnlinkedAuthor(canonicalOwner, canonicalName, defaultBranch, authorName);
		} else {
			scanResult = scanSinglePage(canonicalOwner, canonicalName, defaultBranch, authorLogin);
		}

		// Persist repository and matching valid commits atomically in one DB transaction.
		Instant nowUtc = clock.instant();
		Long internalRepositoryId = persistScanAtomically(resolved, defaultBranch, scanResult.commits(), nowUtc);

		List<CommitTimelineItemResponse> responseItems = scanResult.commits().stream()
				.map(NormalizedCommit::toResponse)
				.toList();

		return new CommitTimelineResponse(
				internalRepositoryId,
				resolved.id(),
				canonicalOwner,
				canonicalName,
				resolved.fullName(),
				defaultBranch,
				resolved.htmlUrl(),
				filterType,
				authorFilter,
				scanResult.scannedCommits(),
				scanResult.skippedMergeCommits(),
				scanResult.truncated(),
				responseItems
		);
	}

	private GitHubRepository fetchPublicRepository(String owner, String repo) {
		GitHubResponse<GitHubRepository> response = gitHubClient.getRepository(owner, repo);
		GitHubRepository repository = response.body();
		if (repository == null
				|| repository.id() == null || repository.id() <= 0
				|| repository.name() == null || repository.name().isBlank()
				|| repository.owner() == null
				|| repository.owner().login() == null || repository.owner().login().isBlank()
				|| repository.isPrivate() == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
		if (Boolean.TRUE.equals(repository.isPrivate())) {
			throw GitHubApiException.resourceNotFound();
		}
		return repository;
	}

	private ScanResult scanSinglePage(String owner, String repo, String defaultBranch, String authorLogin) {
		int limit = scanProperties.timelineCommitLimit();
		GitHubResponse<List<GitHubCommit>> response;
		try {
			response = gitHubClient.listCommits(owner, repo, defaultBranch, authorLogin, 1, limit, null);
		} catch (GitHubApiException ex) {
			if (isEmptyRepository(ex)) {
				return new ScanResult(0, 0, false, List.of());
			}
			throw ex;
		}

		List<GitHubCommit> pageCommits = response.body();
		if (pageCommits == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		int scannedCommits = 0;
		int skippedMergeCommits = 0;
		List<NormalizedCommit> normalizedCommits = new ArrayList<>();

		for (GitHubCommit commit : pageCommits) {
			scannedCommits++;
			NormalizedCommit normalized = toNormalizedCommit(commit, owner, repo);
			if (normalized == null) {
				continue;
			}
			if (normalized.isSkipped()) {
				skippedMergeCommits++;
			}
			normalizedCommits.add(normalized);
		}

		return new ScanResult(scannedCommits, skippedMergeCommits, response.nextPageUrl() != null, normalizedCommits);
	}

	private ScanResult scanForUnlinkedAuthor(
			String owner,
			String repo,
			String defaultBranch,
			String normalizedTargetName
	) {
		String targetLower = normalizedTargetName.toLowerCase(Locale.ROOT);
		int limit = scanProperties.authorDiscoveryCommitLimit();
		int scannedCommits = 0;
		int skippedMergeCommits = 0;
		boolean truncated = false;
		List<NormalizedCommit> matchedCommits = new ArrayList<>();

		for (int page = 1; scannedCommits < limit; page++) {
			int remaining = limit - scannedCommits;
			int pageSize = Math.min(MAX_COMMITS_PER_PAGE, remaining);

			GitHubResponse<List<GitHubCommit>> response;
			try {
				response = gitHubClient.listCommits(owner, repo, defaultBranch, null, page, pageSize, null);
			} catch (GitHubApiException ex) {
				if (isEmptyRepository(ex)) {
					return new ScanResult(0, 0, false, List.of());
				}
				throw ex;
			}

			List<GitHubCommit> pageCommits = response.body();
			if (pageCommits == null) {
				throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
			}
			if (pageCommits.isEmpty()) {
				truncated = false;
				break;
			}

			int toProcess = Math.min(pageCommits.size(), remaining);
			for (int i = 0; i < toProcess; i++) {
				GitHubCommit commit = pageCommits.get(i);
				scannedCommits++;

				NormalizedCommit normalized = toNormalizedCommit(commit, owner, repo);
				if (normalized == null) {
					continue;
				}
				if (normalized.authorLogin() != null) {
					continue;
				}
				if (normalized.authorName() == null
						|| !normalized.authorName().toLowerCase(Locale.ROOT).equals(targetLower)) {
					continue;
				}
				if (normalized.isSkipped()) {
					skippedMergeCommits++;
				}
				matchedCommits.add(normalized);
			}

			if (pageCommits.size() > remaining) {
				truncated = true;
				break;
			}
			if (scannedCommits == limit) {
				truncated = response.nextPageUrl() != null;
				break;
			}
			if (response.nextPageUrl() == null) {
				truncated = false;
				break;
			}
		}

		return new ScanResult(scannedCommits, skippedMergeCommits, truncated, matchedCommits);
	}

	private NormalizedCommit toNormalizedCommit(GitHubCommit commit, String owner, String repo) {
		if (commit == null
				|| commit.sha() == null || commit.sha().isBlank() || commit.sha().length() > MAX_SHA_LENGTH
				|| commit.parents() == null) {
			log.warn("Skipping structurally invalid commit in {}/{}", owner, repo);
			return null;
		}

		String authorLogin = (commit.author() != null) ? normalizeBlankToNull(commit.author().login()) : null;
		GitHubCommitDetail detail = commit.commit();
		GitHubCommitAuthor commitAuthor = (detail != null) ? detail.author() : null;

		String authorName = (commitAuthor != null) ? normalizeWhitespace(commitAuthor.name()) : null;
		String authorEmail = (commitAuthor != null) ? normalizeEmail(commitAuthor.email()) : null;
		Instant committedAt = (commitAuthor != null) ? parseDateSafely(commitAuthor.date()) : null;
		String message = (detail != null) ? detail.message() : null;

		int parentCount = commit.parents().size();
		boolean isSkipped = parentCount > 1;

		return new NormalizedCommit(
				commit.sha(),
				authorLogin,
				authorName,
				authorEmail,
				committedAt,
				message,
				parentCount,
				isSkipped
		);
	}

	private Long persistScanAtomically(
			GitHubRepository repo,
			String defaultBranch,
			List<NormalizedCommit> commits,
			Instant nowUtc
	) {
		return transactionTemplate.execute(status -> {
			repositoryJpaRepository.upsertRepository(
					repo.id(),
					repo.owner().login(),
					repo.name(),
					repo.fullName(),
					defaultBranch,
					repo.htmlUrl(),
					repo.description(),
					repo.language(),
					repo.fork(),
					repo.archived(),
					repo.updatedAt(),
					nowUtc,
					nowUtc
			);

			RepositoryEntity persistedRepo = repositoryJpaRepository.findByGithubRepoId(repo.id())
					.orElseThrow(() -> new IllegalStateException("Upserted repository could not be loaded"));

			for (NormalizedCommit commit : commits) {
				commitJpaRepository.upsertCommit(
						persistedRepo.getId(),
						commit.sha(),
						commit.authorLogin(),
						commit.authorName(),
						commit.authorEmail(),
						commit.committedAt(),
						commit.message(),
						commit.parentCount(),
						commit.isSkipped(),
						nowUtc
				);
			}
			return persistedRepo.getId();
		});
	}

	private static boolean isEmptyRepository(GitHubApiException ex) {
		return ex.getStatus() == HttpStatus.CONFLICT
				&& RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY.equals(ex.getCode());
	}

	private static Instant parseDateSafely(String rawDate) {
		if (rawDate == null || rawDate.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(rawDate.trim());
		} catch (DateTimeParseException ex) {
			log.debug("Ignoring unparseable commit author date");
			return null;
		}
	}

	private static String normalizeBlankToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	private static String normalizeWhitespace(String value) {
		if (value == null) {
			return null;
		}
		String collapsed = value.trim().replaceAll("\\s+", " ");
		return collapsed.isEmpty() ? null : collapsed;
	}

	private static String normalizeEmail(String value) {
		if (value == null) {
			return null;
		}
		String normalized = value.trim().toLowerCase(Locale.ROOT);
		return normalized.isEmpty() ? null : normalized;
	}

	private record ScanResult(
			int scannedCommits,
			int skippedMergeCommits,
			boolean truncated,
			List<NormalizedCommit> commits
	) {
	}

	private record NormalizedCommit(
			String sha,
			String authorLogin,
			String authorName,
			String authorEmail,
			Instant committedAt,
			String message,
			int parentCount,
			boolean isSkipped
	) {
		private CommitTimelineItemResponse toResponse() {
			return new CommitTimelineItemResponse(
					sha,
					authorLogin,
					authorName,
					committedAt,
					message,
					parentCount,
					isSkipped
			);
		}
	}
}
