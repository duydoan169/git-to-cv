package org.example.backend.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubLinkHeaderParserTest {

	@Test
	void extractsNextUrlFromMultipleLinks() {
		String header = "<https://api.github.com/repositories/1/commits?page=1>; rel=\"prev\", "
				+ "<https://api.github.com/repositories/1/commits?page=3>; rel=\"next\", "
				+ "<https://api.github.com/repositories/1/commits?page=10>; rel=\"last\"";

		assertThat(GitHubLinkHeaderParser.extractNextUrl(header))
				.isEqualTo("https://api.github.com/repositories/1/commits?page=3");
	}

	@Test
	void extractsNextUrlFromSingleEntryAndUnquotedOrMixedCaseRel() {
		assertThat(GitHubLinkHeaderParser.extractNextUrl(
				"<https://api.github.com/users/octocat/repos?page=2>; rel=\"next\""))
				.isEqualTo("https://api.github.com/users/octocat/repos?page=2");

		assertThat(GitHubLinkHeaderParser.extractNextUrl(
				"<https://api.github.com/users/octocat/repos?page=2>; rel=NEXT"))
				.isEqualTo("https://api.github.com/users/octocat/repos?page=2");

		assertThat(GitHubLinkHeaderParser.extractNextUrl(
				"<https://api.github.com/users/octocat/repos?page=2>; title=\"p2\"; rel=\"first next\""))
				.isEqualTo("https://api.github.com/users/octocat/repos?page=2");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {
			"   ",
			"<https://api.github.com/repositories/1/commits?page=1>; rel=\"prev\"",
			"<https://api.github.com/repositories/1/commits?page=1>; rel=\"prev\", <https://api.github.com/repositories/1/commits?page=10>; rel=\"last\"",
			"malformed-header"
	})
	void returnsNullWhenNoNextLinkExists(String header) {
		assertThat(GitHubLinkHeaderParser.extractNextUrl(header)).isNull();
	}
}
