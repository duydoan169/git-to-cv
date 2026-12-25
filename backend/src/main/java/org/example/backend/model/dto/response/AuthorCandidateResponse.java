package org.example.backend.model.dto.response;

import org.example.backend.model.enums.AuthorType;

public record AuthorCandidateResponse(
		AuthorType type,
		String login,
		String displayName,
		int commitCount
) {
}
