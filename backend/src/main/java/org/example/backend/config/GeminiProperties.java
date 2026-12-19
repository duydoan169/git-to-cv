package org.example.backend.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.gemini")
public record GeminiProperties(
		@NotBlank String baseUrl,
		@NotBlank String apiKey,
		@NotBlank String model,
		String thinkingLevel,
		@Min(1) int connectTimeoutMs,
		@Min(1) int readTimeoutMs
) {
}
