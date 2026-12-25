package org.example.backend.util;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

public final class GitHubUrlParser {

	public static final int USERNAME_OR_OWNER_MAX_LENGTH = 39;
	public static final String USERNAME_OR_OWNER_REGEX = "^(?!.*--)[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$";

	public static final int REPO_MAX_LENGTH = 100;
	public static final String REPO_REGEX = "^(?!(?:\\.|\\.\\.)$)[A-Za-z0-9._-]{1,100}$";

	private static final String INVALID_URL_MESSAGE = "Only standard public GitHub repository URLs are supported";
	private static final Pattern OWNER_PATTERN = Pattern.compile(USERNAME_OR_OWNER_REGEX);
	private static final Pattern REPO_PATTERN = Pattern.compile(REPO_REGEX);

	private GitHubUrlParser() {
	}

	public record ParsedRepository(String owner, String repo) {
	}

	public static ParsedRepository parseRepositoryUrl(String rawUrl) {
		if (rawUrl == null || rawUrl.isBlank()) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		String trimmed = rawUrl.trim();
		if (trimmed.contains("?") || trimmed.contains("#")) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		URI uri;
		try {
			uri = URI.create(trimmed);
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE, ex);
		}

		if (uri.getScheme() == null || !"https".equalsIgnoreCase(uri.getScheme())) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}
		if (uri.getHost() == null || !"github.com".equalsIgnoreCase(uri.getHost())) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}
		if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		String rawPath = uri.getRawPath();
		if (rawPath == null || !rawPath.startsWith("/")) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		String pathWithoutLeading = rawPath.substring(1);
		if (pathWithoutLeading.endsWith("/")) {
			pathWithoutLeading = pathWithoutLeading.substring(0, pathWithoutLeading.length() - 1);
		}
		if (pathWithoutLeading.isEmpty() || pathWithoutLeading.endsWith("/")) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		String[] segments = pathWithoutLeading.split("/", -1);
		if (segments.length != 2) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		String owner = segments[0];
		String repo = segments[1];
		if (repo.endsWith(".git")) {
			repo = repo.substring(0, repo.length() - 4);
		}

		if (owner.length() > USERNAME_OR_OWNER_MAX_LENGTH || !OWNER_PATTERN.matcher(owner).matches()) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}
		if (repo.isEmpty() || repo.length() > REPO_MAX_LENGTH || !REPO_PATTERN.matcher(repo).matches()) {
			throw new IllegalArgumentException(INVALID_URL_MESSAGE);
		}

		return new ParsedRepository(owner, repo);
	}

	public static boolean isSameOrigin(String baseUrl, String candidateUrl) {
		if (baseUrl == null || baseUrl.isBlank() || candidateUrl == null || candidateUrl.isBlank()) {
			return false;
		}
		try {
			URI base = URI.create(baseUrl.trim());
			URI candidate = URI.create(candidateUrl.trim());
			if (base.getScheme() == null || base.getHost() == null
					|| candidate.getScheme() == null || candidate.getHost() == null) {
				return false;
			}
			String baseScheme = base.getScheme().toLowerCase(Locale.ROOT);
			String candidateScheme = candidate.getScheme().toLowerCase(Locale.ROOT);
			return baseScheme.equals(candidateScheme)
					&& base.getHost().equalsIgnoreCase(candidate.getHost())
					&& effectivePort(base, baseScheme) == effectivePort(candidate, candidateScheme);
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private static int effectivePort(URI uri, String scheme) {
		if (uri.getPort() != -1) {
			return uri.getPort();
		}
		return switch (scheme) {
			case "https" -> 443;
			case "http" -> 80;
			default -> -1;
		};
	}
}
