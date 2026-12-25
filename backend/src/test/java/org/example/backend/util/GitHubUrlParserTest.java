package org.example.backend.util;

import org.example.backend.util.GitHubUrlParser.ParsedRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitHubUrlParserTest {

	@ParameterizedTest
	@ValueSource(strings = {
			"https://github.com/octocat/Hello-World",
			"https://github.com/octocat/Hello-World/",
			"https://github.com/octocat/Hello-World.git",
			"https://github.com/octocat/Hello-World.git/",
			"  https://github.com/octocat/Hello-World  ",
			"https://GITHUB.COM/octocat/Hello-World"
	})
	void parsesStandardHttpsGitHubUrls(String url) {
		ParsedRepository parsed = GitHubUrlParser.parseRepositoryUrl(url);
		assertThat(parsed.owner()).isEqualTo("octocat");
		assertThat(parsed.repo()).isEqualTo("Hello-World");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"https://github.com/a/b",
			"https://github.com/my-org/my.repo_v2-beta",
			"https://github.com/my-org/foo--bar",
			"https://github.com/my-org/.github"
	})
	void acceptsValidOwnerAndRepoNames(String url) {
		ParsedRepository parsed = GitHubUrlParser.parseRepositoryUrl(url);
		assertThat(parsed.owner()).isNotBlank();
		assertThat(parsed.repo()).isNotBlank();
	}

	@Test
	void acceptsMaxLengthOwnerAndRepoNames() {
		String maxOwner = "a".repeat(39);
		String maxRepo = "b".repeat(100);
		ParsedRepository parsed = GitHubUrlParser.parseRepositoryUrl("https://github.com/" + maxOwner + "/" + maxRepo);
		assertThat(parsed.owner()).isEqualTo(maxOwner);
		assertThat(parsed.repo()).isEqualTo(maxRepo);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {
			"   ",
			"http://github.com/octocat/Hello-World",
			"ftp://github.com/octocat/Hello-World",
			"git://github.com/octocat/Hello-World.git",
			"ssh://git@github.com/octocat/Hello-World.git",
			"https://gitlab.com/octocat/Hello-World",
			"https://www.github.com/octocat/Hello-World",
			"https://user@github.com/octocat/Hello-World",
			"https://github.com:8443/octocat/Hello-World",
			"https://github.com/octocat/Hello-World/tree/main",
			"https://github.com/octocat/Hello-World/blob/main/README.md",
			"https://github.com/octocat/Hello-World/issues",
			"https://github.com/octocat/Hello-World/commits",
			"https://github.com/octocat/Hello-World?tab=readme",
			"https://github.com/octocat/Hello-World?",
			"https://github.com/octocat/Hello-World#section",
			"https://github.com/octocat/Hello-World#",
			"octocat/Hello-World",
			"https://github.com/octocat",
			"https://github.com/octocat/",
			"https://github.com/octocat//Hello-World",
			"https://github.com/octocat/Hello-World//",
			"https://github.com/owner/.",
			"https://github.com/owner/..",
			"https://github.com/./repo",
			"https://github.com/../repo",
			"https://github.com/owner/.git",
			"https://github.com/owner/.git/",
			"https://github.com/owner/..git",
			"https://github.com/owner/...git",
			"https://github.com/-leading/repo",
			"https://github.com/trailing-/repo",
			"https://github.com/double--hyphen/repo"
	})
	void rejectsInvalidUrls(String url) {
		assertThatThrownBy(() -> GitHubUrlParser.parseRepositoryUrl(url))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Only standard public GitHub repository URLs are supported");
	}

	@Test
	void rejectsOverlongOwnerAndRepoNames() {
		String tooLongOwner = "a".repeat(40);
		String tooLongRepo = "b".repeat(101);

		assertThatThrownBy(() -> GitHubUrlParser.parseRepositoryUrl("https://github.com/" + tooLongOwner + "/repo"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GitHubUrlParser.parseRepositoryUrl("https://github.com/octocat/" + tooLongRepo))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void validatesSameOriginAgainstBaseUrl() {
		String base = "https://api.github.com";

		assertThat(GitHubUrlParser.isSameOrigin(base, "https://api.github.com/repos/a/b?page=2")).isTrue();
		assertThat(GitHubUrlParser.isSameOrigin(base, "https://API.GITHUB.COM:443/repos/a/b")).isTrue();
		assertThat(GitHubUrlParser.isSameOrigin(base, "http://api.github.com/repos/a/b")).isFalse();
		assertThat(GitHubUrlParser.isSameOrigin(base, "https://evil.example.com/repos/a/b")).isFalse();
		assertThat(GitHubUrlParser.isSameOrigin(base, "https://api.github.com:8443/repos/a/b")).isFalse();
		assertThat(GitHubUrlParser.isSameOrigin(base, null)).isFalse();
		assertThat(GitHubUrlParser.isSameOrigin(base, "   ")).isFalse();
		assertThat(GitHubUrlParser.isSameOrigin(base, "not a uri")).isFalse();
	}
}
