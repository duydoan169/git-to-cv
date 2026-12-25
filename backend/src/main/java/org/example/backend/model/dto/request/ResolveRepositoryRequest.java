package org.example.backend.model.dto.request;

import jakarta.validation.constraints.NotBlank;

public record ResolveRepositoryRequest(
		@NotBlank(message = "Repository URL is required")
		String url
) {
}
