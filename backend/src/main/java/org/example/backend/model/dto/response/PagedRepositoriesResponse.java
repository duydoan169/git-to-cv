package org.example.backend.model.dto.response;

import java.util.List;

public record PagedRepositoriesResponse(
		String username,
		int page,
		int perPage,
		boolean hasNext,
		List<RepositorySummaryResponse> repositories
) {
}
