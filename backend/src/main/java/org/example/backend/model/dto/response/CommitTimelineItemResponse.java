package org.example.backend.model.dto.response;

import java.time.Instant;

public record CommitTimelineItemResponse(
		String sha,
		String authorLogin,
		String authorName,
		Instant committedAt,
		String message,
		int parentCount,
		boolean isSkipped
) {
}
