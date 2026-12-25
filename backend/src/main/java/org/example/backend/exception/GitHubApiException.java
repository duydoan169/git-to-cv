package org.example.backend.exception;

import org.springframework.http.HttpStatus;

public class GitHubApiException extends ApiException {

	public static final String INVALID_REPOSITORY_URL = "INVALID_REPOSITORY_URL";
	public static final String GITHUB_RESOURCE_NOT_FOUND = "GITHUB_RESOURCE_NOT_FOUND";
	public static final String GITHUB_AUTH_ERROR = "GITHUB_AUTH_ERROR";
	public static final String GITHUB_ACCESS_FORBIDDEN = "GITHUB_ACCESS_FORBIDDEN";
	public static final String GITHUB_RATE_LIMITED = "GITHUB_RATE_LIMITED";
	public static final String GITHUB_UPSTREAM_ERROR = "GITHUB_UPSTREAM_ERROR";
	public static final String GITHUB_TIMEOUT = "GITHUB_TIMEOUT";

	public GitHubApiException(HttpStatus status, String code, String message) {
		super(status, code, message);
	}

	public GitHubApiException(HttpStatus status, String code, String message, Throwable cause) {
		super(status, code, message, cause);
	}

	public static GitHubApiException invalidRepositoryUrl(String message) {
		return new GitHubApiException(HttpStatus.BAD_REQUEST, INVALID_REPOSITORY_URL, message);
	}

	public static GitHubApiException resourceNotFound() {
		return new GitHubApiException(
				HttpStatus.NOT_FOUND,
				GITHUB_RESOURCE_NOT_FOUND,
				"GitHub user or repository was not found"
		);
	}

	public static GitHubApiException authError() {
		return new GitHubApiException(
				HttpStatus.BAD_GATEWAY,
				GITHUB_AUTH_ERROR,
				"GitHub API authentication failed"
		);
	}

	public static GitHubApiException accessForbidden() {
		return new GitHubApiException(
				HttpStatus.FORBIDDEN,
				GITHUB_ACCESS_FORBIDDEN,
				"Access to the GitHub resource is forbidden"
		);
	}

	public static GitHubApiException rateLimited() {
		return new GitHubApiException(
				HttpStatus.TOO_MANY_REQUESTS,
				GITHUB_RATE_LIMITED,
				"GitHub API rate limit exceeded. Please try again later."
		);
	}

	public static GitHubApiException upstreamError(String message) {
		return new GitHubApiException(HttpStatus.BAD_GATEWAY, GITHUB_UPSTREAM_ERROR, message);
	}

	public static GitHubApiException upstreamError(String message, Throwable cause) {
		return new GitHubApiException(HttpStatus.BAD_GATEWAY, GITHUB_UPSTREAM_ERROR, message, cause);
	}

	public static GitHubApiException timeout() {
		return new GitHubApiException(
				HttpStatus.GATEWAY_TIMEOUT,
				GITHUB_TIMEOUT,
				"GitHub API request timed out"
		);
	}

	public static GitHubApiException timeout(Throwable cause) {
		return new GitHubApiException(
				HttpStatus.GATEWAY_TIMEOUT,
				GITHUB_TIMEOUT,
				"GitHub API request timed out",
				cause
		);
	}
}
