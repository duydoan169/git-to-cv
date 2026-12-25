package org.example.backend.model.dto.response;

import java.util.List;

public record AuthorDiscoveryResponse(
		String owner,
		String repo,
		String defaultBranch,
		int scannedCommits,
		int excludedMergeCommits,
		boolean truncated,
		List<AuthorCandidateResponse> authors
) {
}
