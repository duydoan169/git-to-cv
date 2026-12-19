package org.example.backend.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.github")
public record GitHubProperties(
		@NotBlank String baseUrl,
		@NotBlank String token,
		@Min(1) int connectTimeoutMs,
		@Min(1) int readTimeoutMs
) {
}
