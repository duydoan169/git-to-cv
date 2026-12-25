package org.example.backend.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public interface GitHubClient {

	default GitHubResponse<List<GitHubRepository>> listUserRepositories(String username, int page, int perPage) {
		return listUserRepositories(username, page, perPage, null);
	}

	GitHubResponse<List<GitHubRepository>> listUserRepositories(
			String username,
			int page,
			int perPage,
			String ifNoneMatch
	);

	default GitHubResponse<GitHubRepository> getRepository(String owner, String repo) {
		return getRepository(owner, repo, null);
	}

	GitHubResponse<GitHubRepository> getRepository(String owner, String repo, String ifNoneMatch);

	default GitHubResponse<List<GitHubCommit>> listCommits(
			String owner,
			String repo,
			String branch,
			int page,
			int perPage
	) {
		return listCommits(owner, repo, branch, null, page, perPage, null);
	}

	default GitHubResponse<List<GitHubCommit>> listCommits(
			String owner,
			String repo,
			String branch,
			int page,
			int perPage,
			String ifNoneMatch
	) {
		return listCommits(owner, repo, branch, null, page, perPage, ifNoneMatch);
	}

	GitHubResponse<List<GitHubCommit>> listCommits(
			String owner,
			String repo,
			String branch,
			String author,
			int page,
			int perPage,
			String ifNoneMatch
	);

	default GitHubResponse<GitHubCommitDetailResponse> getCommit(String owner, String repo, String sha) {
		return getCommit(owner, repo, sha, null);
	}

	GitHubResponse<GitHubCommitDetailResponse> getCommit(
			String owner,
			String repo,
			String sha,
			String ifNoneMatch
	);

	record GitHubResponse<T>(
			T body,
			String etag,
			boolean notModified,
			String nextPageUrl
	) {
	}

	record GitHubRepository(
			Long id,
			String name,
			@JsonProperty("full_name") String fullName,
			GitHubUser owner,
			@JsonProperty("default_branch") String defaultBranch,
			@JsonProperty("html_url") String htmlUrl,
			String description,
			String language,
			boolean fork,
			boolean archived,
			@JsonProperty("private") Boolean isPrivate,
			@JsonProperty("updated_at") Instant updatedAt
	) {
	}

	record GitHubUser(String login) {
	}

	record GitHubCommit(
			String sha,
			GitHubUser author,
			GitHubCommitDetail commit,
			List<GitHubCommitParent> parents
	) {
	}

	record GitHubCommitDetail(GitHubCommitAuthor author, String message) {
	}

	record GitHubCommitAuthor(String name, String email, String date) {
	}

	record GitHubCommitParent(String sha) {
	}

	record GitHubCommitDetailResponse(
			String sha,
			GitHubCommitStats stats,
			List<GitHubCommitFile> files
	) {
	}

	record GitHubCommitStats(
			Integer total,
			Integer additions,
			Integer deletions
	) {
	}

	record GitHubCommitFile(
			String filename,
			String status,
			Integer additions,
			Integer deletions,
			Integer changes,
			String patch
	) {
	}
}
