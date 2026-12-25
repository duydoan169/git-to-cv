package org.example.backend.model.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.example.backend.util.GitHubUrlParser;

public record ScanTimelineRequest(
		@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)
		@Pattern(regexp = "^$|^\\s+$|" + GitHubUrlParser.USERNAME_OR_OWNER_REGEX)
		String authorLogin,
		@Size(max = 255)
		String authorName
) {
}
