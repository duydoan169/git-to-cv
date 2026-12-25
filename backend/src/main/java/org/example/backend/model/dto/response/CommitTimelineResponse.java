package org.example.backend.model.dto.response;

import java.util.List;
import org.example.backend.model.enums.AuthorType;

public record CommitTimelineResponse(
		Long repositoryId,
		Long githubRepoId,
		String owner,
		String name,
		String fullName,
		String defaultBranch,
		String htmlUrl,
		AuthorType filterType,
		String authorFilter,
		int scannedCommits,
		int skippedMergeCommits,
		boolean truncated,
		List<CommitTimelineItemResponse> commits
) {
}
