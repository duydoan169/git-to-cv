package org.example.backend.model.dto.response;

import java.time.Instant;

public record RepositorySummaryResponse(
		Long githubRepoId,
		String owner,
		String name,
		String fullName,
		String defaultBranch,
		String htmlUrl,
		String description,
		String language,
		boolean isFork,
		boolean isArchived,
		Instant updatedAt
) {
}
