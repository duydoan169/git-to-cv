package org.example.backend.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.diff")
public record DiffProperties(
		@Min(1) int maxCharsPerFile,
		@Min(1) int maxInputTokens
) {
}
