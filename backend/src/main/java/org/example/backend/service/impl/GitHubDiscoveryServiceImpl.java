package org.example.backend.service.impl;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.example.backend.config.ScanProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.response.AuthorCandidateResponse;
import org.example.backend.model.dto.response.AuthorDiscoveryResponse;
import org.example.backend.model.dto.response.PagedRepositoriesResponse;
import org.example.backend.model.dto.response.RepositoryDetailsResponse;
import org.example.backend.model.dto.response.RepositorySummaryResponse;
import org.example.backend.model.enums.AuthorType;
import org.example.backend.service.GitHubClient;
import org.example.backend.service.GitHubClient.GitHubCommit;
import org.example.backend.service.GitHubClient.GitHubCommitAuthor;
import org.example.backend.service.GitHubClient.GitHubRepository;
import org.example.backend.service.GitHubClient.GitHubResponse;
import org.example.backend.service.GitHubDiscoveryService;
import org.example.backend.util.GitHubUrlParser;
import org.example.backend.util.GitHubUrlParser.ParsedRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class GitHubDiscoveryServiceImpl implements GitHubDiscoveryService {

	private static final Logger log = LoggerFactory.getLogger(GitHubDiscoveryServiceImpl.class);
	private static final int COMMITS_PER_PAGE = 100;
	private static final String UNKNOWN_AUTHOR_DISPLAY_NAME = "Unknown author";
	private static final String UNKNOWN_AUTHOR_KEY = "unknown:";
	private static final String INVALID_RESPONSE_MESSAGE = "GitHub API returned an invalid response";

	private static final Comparator<AuthorCandidateResponse> AUTHOR_COMPARATOR = Comparator
			.<AuthorCandidateResponse, Integer>comparing(c -> c.type() == AuthorType.GITHUB_ACCOUNT ? 0 : 1)
			.thenComparing(Comparator.comparingInt(AuthorCandidateResponse::commitCount).reversed())
			.thenComparing(AuthorCandidateResponse::displayName, String.CASE_INSENSITIVE_ORDER);

	private final GitHubClient gitHubClient;
	private final ScanProperties scanProperties;

	public GitHubDiscoveryServiceImpl(GitHubClient gitHubClient, ScanProperties scanProperties) {
		this.gitHubClient = gitHubClient;
		this.scanProperties = scanProperties;
	}

	@Override
	public PagedRepositoriesResponse listOwnedRepositories(String username, int page, int perPage) {
		GitHubResponse<List<GitHubRepository>> response = gitHubClient.listUserRepositories(username, page, perPage);
		List<GitHubRepository> rawRepositories = response.body();
		if (rawRepositories == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		List<RepositorySummaryResponse> publicRepositories = new ArrayList<>();
		for (GitHubRepository repo : rawRepositories) {
			validateRepository(repo);
			if (Boolean.TRUE.equals(repo.isPrivate())) {
				continue;
			}
			publicRepositories.add(toSummary(repo));
		}

		boolean hasNext = response.nextPageUrl() != null;
		return new PagedRepositoriesResponse(username, page, perPage, hasNext, publicRepositories);
	}

	@Override
	public RepositoryDetailsResponse resolveRepository(String url) {
		ParsedRepository parsed;
		try {
			parsed = GitHubUrlParser.parseRepositoryUrl(url);
		} catch (IllegalArgumentException ex) {
			throw GitHubApiException.invalidRepositoryUrl(ex.getMessage());
		}

		GitHubRepository repo = fetchPublicRepository(parsed.owner(), parsed.repo());
		return toDetails(repo);
	}

	@Override
	public AuthorDiscoveryResponse discoverAuthors(String owner, String repo) {
		GitHubRepository resolved = fetchPublicRepository(owner, repo);
		String defaultBranch = normalizeBlankToNull(resolved.defaultBranch());
		if (defaultBranch == null) {
			return new AuthorDiscoveryResponse(
					resolved.owner().login(),
					resolved.name(),
					null,
					0,
					0,
					false,
					List.of()
			);
		}

		int limit = scanProperties.authorDiscoveryCommitLimit();
		int maxPages = (limit + COMMITS_PER_PAGE - 1) / COMMITS_PER_PAGE;
		int scannedCommits = 0;
		int excludedMergeCommits = 0;
		boolean truncated = false;

		Map<String, MutableAuthor> authors = new LinkedHashMap<>();

		for (int page = 1; page <= maxPages; page++) {
			GitHubResponse<List<GitHubCommit>> response;
			try {
				response = gitHubClient.listCommits(
						resolved.owner().login(),
						resolved.name(),
						defaultBranch,
						page,
						COMMITS_PER_PAGE
				);
			} catch (GitHubApiException ex) {
				if (ex.getStatus() == HttpStatus.CONFLICT
						&& RestClientGitHubClient.GITHUB_EMPTY_REPOSITORY.equals(ex.getCode())) {
					return new AuthorDiscoveryResponse(
							resolved.owner().login(),
							resolved.name(),
							defaultBranch,
							0,
							0,
							false,
							List.of()
					);
				}
				throw ex;
			}

			List<GitHubCommit> pageCommits = response.body();
			if (pageCommits == null) {
				throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
			}
			if (pageCommits.isEmpty()) {
				break;
			}

			int remaining = limit - scannedCommits;
			boolean pageExceedsRemaining = pageCommits.size() > remaining;
			int toProcess = Math.min(pageCommits.size(), remaining);

			for (int i = 0; i < toProcess; i++) {
				GitHubCommit commit = pageCommits.get(i);
				scannedCommits++;

				if (commit == null || commit.parents() == null) {
					log.warn("Skipping commit with missing parents metadata in {}/{}",
							resolved.owner().login(), resolved.name());
					continue;
				}
				if (commit.parents().size() > 1) {
					excludedMergeCommits++;
					continue;
				}

				recordAuthor(authors, commit);
			}

			if (pageExceedsRemaining) {
				truncated = true;
				break;
			}

			boolean limitReached = scannedCommits >= limit;
			if (limitReached) {
				truncated = response.nextPageUrl() != null;
				break;
			}

			if (response.nextPageUrl() == null) {
				break;
			}
		}

		List<AuthorCandidateResponse> sortedAuthors = authors.values().stream()
				.map(MutableAuthor::toResponse)
				.sorted(AUTHOR_COMPARATOR)
				.toList();

		return new AuthorDiscoveryResponse(
				resolved.owner().login(),
				resolved.name(),
				defaultBranch,
				scannedCommits,
				excludedMergeCommits,
				truncated,
				sortedAuthors
		);
	}

	private GitHubRepository fetchPublicRepository(String owner, String repo) {
		GitHubResponse<GitHubRepository> response = gitHubClient.getRepository(owner, repo);
		GitHubRepository repository = response.body();
		validateRepository(repository);
		if (Boolean.TRUE.equals(repository.isPrivate())) {
			throw GitHubApiException.resourceNotFound();
		}
		return repository;
	}

	private void validateRepository(GitHubRepository repo) {
		if (repo == null
				|| repo.id() == null || repo.id() <= 0
				|| repo.name() == null || repo.name().isBlank()
				|| repo.owner() == null
				|| repo.owner().login() == null || repo.owner().login().isBlank()
				|| repo.isPrivate() == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}
	}

	private void recordAuthor(Map<String, MutableAuthor> authors, GitHubCommit commit) {
		String login = (commit.author() != null) ? normalizeBlankToNull(commit.author().login()) : null;
		if (login != null) {
			String key = "github:" + login.toLowerCase(Locale.ROOT);
			MutableAuthor entry = authors.computeIfAbsent(
					key,
					k -> new MutableAuthor(AuthorType.GITHUB_ACCOUNT, login, login, false)
			);
			entry.commitCount++;
			return;
		}

		GitHubCommitAuthor commitAuthor = (commit.commit() != null) ? commit.commit().author() : null;
		String normalizedName = (commitAuthor != null) ? normalizeWhitespace(commitAuthor.name()) : null;
		String normalizedEmail = (commitAuthor != null) ? normalizeEmail(commitAuthor.email()) : null;

		if (normalizedEmail != null) {
			String key = "email:" + normalizedEmail;
			MutableAuthor existing = authors.get(key);
			if (existing == null) {
				boolean hasRealName = normalizedName != null;
				String displayName = hasRealName ? normalizedName : UNKNOWN_AUTHOR_DISPLAY_NAME;
				existing = new MutableAuthor(AuthorType.UNLINKED_GIT_AUTHOR, null, displayName, hasRealName);
				authors.put(key, existing);
			} else if (!existing.hasRealName && normalizedName != null) {
				existing.displayName = normalizedName;
				existing.hasRealName = true;
			}
			existing.commitCount++;
			return;
		}

		if (normalizedName != null) {
			String key = "name:" + normalizedName.toLowerCase(Locale.ROOT);
			MutableAuthor entry = authors.computeIfAbsent(
					key,
					k -> new MutableAuthor(AuthorType.UNLINKED_GIT_AUTHOR, null, normalizedName, true)
			);
			entry.commitCount++;
			return;
		}

		MutableAuthor unknown = authors.computeIfAbsent(
				UNKNOWN_AUTHOR_KEY,
				k -> new MutableAuthor(AuthorType.UNLINKED_GIT_AUTHOR, null, UNKNOWN_AUTHOR_DISPLAY_NAME, false)
		);
		unknown.commitCount++;
	}

	private RepositorySummaryResponse toSummary(GitHubRepository repo) {
		return new RepositorySummaryResponse(
				repo.id(),
				repo.owner().login(),
				repo.name(),
				repo.fullName(),
				normalizeBlankToNull(repo.defaultBranch()),
				repo.htmlUrl(),
				repo.description(),
				repo.language(),
				repo.fork(),
				repo.archived(),
				repo.updatedAt()
		);
	}

	private RepositoryDetailsResponse toDetails(GitHubRepository repo) {
		return new RepositoryDetailsResponse(
				repo.id(),
				repo.owner().login(),
				repo.name(),
				repo.fullName(),
				normalizeBlankToNull(repo.defaultBranch()),
				repo.htmlUrl(),
				repo.description(),
				repo.language(),
				repo.fork(),
				repo.archived(),
				repo.updatedAt()
		);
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

	private static final class MutableAuthor {
		private final AuthorType type;
		private final String login;
		private String displayName;
		private boolean hasRealName;
		private int commitCount;

		private MutableAuthor(AuthorType type, String login, String displayName, boolean hasRealName) {
			this.type = type;
			this.login = login;
			this.displayName = displayName;
			this.hasRealName = hasRealName;
		}

		private AuthorCandidateResponse toResponse() {
			return new AuthorCandidateResponse(type, login, displayName, commitCount);
		}
	}
}
